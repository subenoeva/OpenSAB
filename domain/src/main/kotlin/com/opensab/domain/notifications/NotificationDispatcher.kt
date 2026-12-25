package com.opensab.domain.notifications

import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationEvent
import com.opensab.domain.call.PendingIntentCallCommands
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.message.RemoteInputReplyCommands
import com.opensab.domain.nav.ArrowBits
import com.opensab.domain.nav.ArrowRecognition
import com.opensab.domain.nav.ArrowRecognizer
import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.NavigationPresence
import com.opensab.domain.nav.NavigationReaders

/** What [NotificationDispatcher.onPosted] did, for the listener to log under its own tag. */
sealed interface PostedOutcome {

    data object Call : PostedOutcome

    data class Navigation(val arrow: ArrowRecognition, val instruction: NavInstruction) : PostedOutcome

    /**
     * The app's reader could not read it: nothing was posted and the cluster keeps the last maneuver.
     * [firstForKey] is `true` only the first time for this key since it was posted or last removed.
     */
    data class UnreadableNavigation(val arrow: ArrowRecognition, val firstForKey: Boolean) : PostedOutcome

    data object Message : PostedOutcome

    data object Ignored : PostedOutcome
}

/**
 * Posts each listened notification to the call, message and navigation buses. The listener
 * translates and logs; every decision about where a notification goes is taken here.
 *
 * **Owner of [arrowsByPackage], [activeNavigationKey], [onCluster], [guidingApps] and [unreadableKeys].**
 * One dispatcher serves one listener and is fed from its main thread only.
 *
 * @param interceptNavigation the rider's "Intercept GPS Notifications", read on every notification.
 *   Off, a navigation notification is dropped and the maneuver on the cluster is retired.
 * @param sendIntent fires a call intent: `PendingIntent.send()` in production.
 * @param opensScreen whether that call intent starts an activity.
 * @param isOfThePhone whether the calls that package posts are the phone's own.
 * @param callAudio what the phone's audio is doing right now, for the log.
 * @param sendReply fills the free-form `RemoteInput`s of the action with the text and fires it; the
 *   first argument is the package that posted the notification, for the log.
 */
class NotificationDispatcher<I : Any, A : Any>(
    private val callBus: CallNotificationBus,
    private val messageBus: MessageNotificationBus,
    private val navigationBus: NavigationNotificationBus,
    private val arrowReferences: (String) -> Map<String, ArrowBits>,
    private val interceptNavigation: () -> Boolean,
    private val sendIntent: (I) -> Unit,
    private val opensScreen: (I) -> Boolean = { false },
    private val isOfThePhone: (packageName: String) -> Boolean = { false },
    private val callAudio: () -> String = { "unknown" },
    private val sendReply: suspend (packageName: String, action: A, text: String) -> Boolean
) {

    /** Navigation keys already reported unreadable; a key leaves it when its notification is removed. */
    private val unreadableKeys = mutableSetOf<String>()
    private val arrowsByPackage = mutableMapOf<String, ArrowRecognizer>()
    private var activeNavigationKey: String? = null

    /** What the maneuver on the cluster was read from, to read it again: see [readAgain]. */
    private var onCluster: Guidance<I, A>? = null

    /**
     * The notification each app is guiding with, in the order they started. With two apps at once the
     * cluster keeps to the last to start, instead of swapping maneuvers with every update.
     */
    private val guidingApps = LinkedHashMap<String, Guiding>()

    private data class Guiding(val key: String, val lastPostMillis: Long)

    private class Guidance<I : Any, A : Any>(
        val notification: ListenedNotification<I, A>,
        val arrow: String?,
        val timesOff: Int
    )

    /** [drawArrow] is called only for a navigation notification: drawing the large icon costs. */
    fun onPosted(notification: ListenedNotification<I, A>, drawArrow: () -> ArrowBits?): PostedOutcome =
        onPosted(notification, navigationBus.timesOff, drawArrow)

    /** @param timesOff read before deciding to handle it, so guidance turned off meanwhile stays forgotten. */
    private fun onPosted(notification: ListenedNotification<I, A>, timesOff: Int, drawArrow: () -> ArrowBits?): PostedOutcome {
        val route = notification.route
        if (route != NotificationRoute.CALL) {
            // Whatever the phone app shows of a call names it, although it does not look like one.
            callBus.post(if (notification.isOfAPhoneCall) callOf(notification) else CallNotificationEvent.Removed(notification.key))
        }

        if (route != NotificationRoute.NAVIGATION) stoppedGuiding(notification)

        return when (route) {
            NotificationRoute.CALL -> {
                callBus.post(callOf(notification))
                PostedOutcome.Call
            }

            NotificationRoute.NAVIGATION -> {
                if (!interceptNavigation()) {
                    guidingApps.clear()
                    clearCluster()
                    return PostedOutcome.Ignored
                }
                val packageName = notification.packageName
                val reader = NavigationReaders.readerFor(packageName) ?: return PostedOutcome.Ignored
                when (reader.presence(notification.toNavigationNotification(arrow = null))) {
                    NavigationPresence.GUIDING -> Unit
                    NavigationPresence.NOTHING_NEW -> return PostedOutcome.Ignored
                    NavigationPresence.NOT_GUIDING -> {
                        stoppedGuiding(notification)
                        return PostedOutcome.Ignored
                    }
                }
                if (givesWay(notification)) return PostedOutcome.Ignored
                val arrows = arrowsByPackage.getOrPut(packageName) {
                    ArrowRecognizer { arrowReferences(packageName) }
                }
                val arrow = if (reader.arrowDrawables.isEmpty()) ArrowRecognition.NoArrow else arrows.recognize(drawArrow())
                val name = (arrow as? ArrowRecognition.Known)?.match?.name
                val instruction = read(notification, name)
                    ?: return PostedOutcome.UnreadableNavigation(arrow, unreadableKeys.add(notification.key))
                if (!navigationBus.post(instruction, timesOff)) return PostedOutcome.Ignored
                activeNavigationKey = notification.key
                onCluster = Guidance(notification, name, timesOff)
                guidingApps[packageName] = Guiding(notification.key, notification.postTimeMillis)
                PostedOutcome.Navigation(arrow, instruction)
            }

            NotificationRoute.MESSAGE -> {
                messageBus.post(
                    MessageNotificationEvent.Posted(
                        notification = notification.toMessageNotification(),
                        reply = RemoteInputReplyCommands(notification.replyAction()) { action, text ->
                            sendReply(notification.packageName, action, text)
                        }
                    )
                )
                PostedOutcome.Message
            }

            NotificationRoute.IGNORE -> PostedOutcome.Ignored
        }
    }

    private fun read(notification: ListenedNotification<I, A>, arrow: String?): NavInstruction? =
        NavigationReaders.readerFor(notification.packageName)
            ?.read(notification.toNavigationNotification(arrow))
            ?.copy(timestamp = notification.postTimeMillis, sourcePackage = notification.packageName)

    /**
     * Reads again what [packageName] has on the cluster, now that more is known about the app. It is
     * always its latest notification, so nothing newer is replaced; once retired, or with another app
     * on the cluster, there is nothing to read.
     */
    fun readAgain(packageName: String) {
        val guidance = onCluster?.takeIf { it.notification.packageName == packageName } ?: return
        if (!interceptNavigation()) return
        read(guidance.notification, guidance.arrow)?.let { navigationBus.post(it, guidance.timesOff) }
    }

    /** Only the notification an app guides with ends its guidance: the others it posts do not count. */
    private fun stoppedGuiding(notification: ListenedNotification<I, A>) {
        if (guidingApps[notification.packageName]?.key == notification.key) guidingApps.remove(notification.packageName)
        if (notification.key == activeNavigationKey) clearCluster()
    }

    private fun clearCluster() {
        activeNavigationKey = null
        onCluster = null
        navigationBus.post(null)
    }

    /** `true` while another app that started guiding after this one is still at it. */
    private fun givesWay(notification: ListenedNotification<I, A>): Boolean {
        val packageName = notification.packageName
        val postTimeMillis = notification.postTimeMillis
        val lastPost = guidingApps[packageName]?.lastPostMillis ?: return false
        val (leader, leading) = guidingApps.entries.last()
        if (leader == packageName) return false
        val silent = DefaultNavigationManager.APP_SILENT_MILLIS
        if (postTimeMillis - leading.lastPostMillis < silent && postTimeMillis - lastPost < silent) {
            guidingApps[packageName] = Guiding(notification.key, postTimeMillis)
            return true
        }
        guidingApps.remove(packageName)
        return false
    }

    /**
     * The calls among [active], and what says it is one without the `CallStyle` that would tell whether it
     * rings. Touches nothing of this dispatcher, so it may be asked from any thread.
     */
    fun callsIn(active: Sequence<ListenedNotification<I, A>>): List<CallNotificationEvent.Posted> =
        active.filter { it.route == NotificationRoute.CALL || it.category == CATEGORY_CALL || it.isOfAPhoneCall }.map(::callOf).toList()

    /** A call lasts, so its notification cannot be swiped away. That leaves out the missed ones and voicemail. */
    private val ListenedNotification<I, A>.isOfAPhoneCall: Boolean
        get() = !isGroupSummary && isOfThePhone(packageName) && (category == CATEGORY_CALL || ((category == null || isForegroundService) && isOngoing))

    /**
     * What a notification of a call brings, for the log: what it is and what can be pressed, and nothing
     * of who calls. `null` if it is not one, nor says it is.
     */
    fun describeCall(notification: ListenedNotification<I, A>): String? {
        if (notification.route != NotificationRoute.CALL && notification.category != CATEGORY_CALL && !notification.isOfAPhoneCall) return null
        fun I?.describe() = when {
            this == null -> "no"
            opensScreen(this) -> "screen"
            else -> "yes"
        }
        val call = notification.toCallNotification()
        return "callType=${call.callType}, category=${call.category != null}, callStyle=${notification.route == NotificationRoute.CALL}, " +
            "answer=${notification.answerIntent.describe()}, decline=${notification.declineIntent.describe()}, " +
            "hangUp=${notification.hangUpIntent.describe()}, actions=${notification.actions.size}, " +
            "ofThePhone=${isOfThePhone(call.packageName)}, audio=${callAudio()}"
    }

    private fun callOf(notification: ListenedNotification<I, A>) = CallNotificationEvent.Posted(
        notification = notification.toCallNotification().copy(
            isOfThePhone = isOfThePhone(notification.packageName)
        ),
        commands = PendingIntentCallCommands(
            answerIntent = notification.answerIntent,
            declineIntent = notification.declineIntent,
            hangUpIntent = notification.hangUpIntent,
            opensScreen = opensScreen,
            send = sendIntent
        )
    )

    /** Returns the route the removed notification had, for the listener's log. */
    fun onRemoved(notification: ListenedNotification<I, A>): NotificationRoute {
        val route = notification.route
        callBus.post(CallNotificationEvent.Removed(notification.key))
        unreadableKeys.remove(notification.key)
        when (route) {
            NotificationRoute.NAVIGATION -> {
                if (activeNavigationKey == null) navigationBus.post(null)
                stoppedGuiding(notification)
            }
            NotificationRoute.MESSAGE -> messageBus.post(MessageNotificationEvent.Removed(notification.key))
            NotificationRoute.CALL, NotificationRoute.IGNORE -> Unit
        }
        return route
    }

    /**
     * Restores the calls and the guidance going on, not the messages: those already happened. Nor the
     * guidance forgotten when the rider turned the interception off, until its app posts again.
     */
    fun onListenerConnected(
        active: Sequence<ListenedNotification<I, A>>,
        drawArrow: (ListenedNotification<I, A>) -> ArrowBits? = { null }
    ) {
        val timesOff = navigationBus.timesOff
        val (calls, others) = active.partition { it.route == NotificationRoute.CALL || it.isOfAPhoneCall }
        calls.forEach { onPosted(it) { null } }
        // Oldest first, so that the app that spoke last is the one left on the cluster.
        others.filter { it.route == NotificationRoute.NAVIGATION && it.postTimeMillis > navigationBus.forgottenUntilMillis }
            .sortedBy { it.postTimeMillis }
            .forEach { onPosted(it, timesOff) { drawArrow(it) } }
    }

    fun onListenerDisconnected() {
        unreadableKeys.clear()
        arrowsByPackage.clear()
        guidingApps.clear()
        clearCluster()
        messageBus.post(MessageNotificationEvent.ListenerDisconnected)
        callBus.post(CallNotificationEvent.ListenerDisconnected)
    }

    private companion object {
        const val CATEGORY_CALL = "call"
    }
}
