package com.opensab.domain.notifications

import com.opensab.domain.call.CallNotification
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

    data class Call(val notification: CallNotification) : PostedOutcome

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
 * **Owner of [arrowsByPackage], [activeNavigationKey], [guidingApps] and [unreadableKeys].**
 * One dispatcher serves one listener and is fed from its main thread only.
 *
 * @param interceptNavigation the rider's "Intercept GPS Notifications", read on every notification.
 *   Off, a navigation notification is dropped and the maneuver on the cluster is retired.
 * @param sendIntent fires a call intent: `PendingIntent.send()` in production.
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
    private val sendReply: suspend (packageName: String, action: A, text: String) -> Boolean
) {

    /** Navigation keys already reported unreadable; a key leaves it when its notification is removed. */
    private val unreadableKeys = mutableSetOf<String>()
    private val arrowsByPackage = mutableMapOf<String, ArrowRecognizer>()
    private var activeNavigationKey: String? = null

    /**
     * When each app that is guiding last said so, in the order they started. With two at once the
     * cluster keeps to the last to start, instead of swapping maneuvers with every update.
     */
    private val guidingApps = LinkedHashMap<String, Long>()

    /** [drawArrow] is called only for a navigation notification: drawing the large icon costs. */
    fun onPosted(notification: ListenedNotification<I, A>, drawArrow: () -> ArrowBits?): PostedOutcome =
        onPosted(notification, navigationBus.timesOff, drawArrow)

    /** @param timesOff read before deciding to handle it, so guidance turned off meanwhile stays forgotten. */
    private fun onPosted(notification: ListenedNotification<I, A>, timesOff: Int, drawArrow: () -> ArrowBits?): PostedOutcome {
        val route = notification.route
        if (route != NotificationRoute.CALL) {
            callBus.post(CallNotificationEvent.Removed(notification.key))
        }

        if (route != NotificationRoute.NAVIGATION && notification.key == activeNavigationKey) {
            retireGuidance(notification.packageName)
        }

        return when (route) {
            NotificationRoute.CALL -> {
                val call = notification.toCallNotification()
                callBus.post(
                    CallNotificationEvent.Posted(
                        notification = call,
                        commands = PendingIntentCallCommands(
                            answerIntent = notification.answerIntent,
                            declineIntent = notification.declineIntent,
                            hangUpIntent = notification.hangUpIntent,
                            fallback = null,
                            send = sendIntent
                        )
                    )
                )
                PostedOutcome.Call(call)
            }

            NotificationRoute.NAVIGATION -> {
                if (!interceptNavigation()) {
                    guidingApps.clear()
                    activeNavigationKey = null
                    navigationBus.post(null)
                    return PostedOutcome.Ignored
                }
                val packageName = notification.packageName
                val reader = NavigationReaders.readerFor(packageName) ?: return PostedOutcome.Ignored
                when (reader.presence(notification.toNavigationNotification(arrow = null))) {
                    NavigationPresence.GUIDING -> Unit
                    NavigationPresence.NOTHING_NEW -> return PostedOutcome.Ignored
                    NavigationPresence.NOT_GUIDING -> {
                        if (notification.key == activeNavigationKey) retireGuidance(packageName) else guidingApps.remove(packageName)
                        return PostedOutcome.Ignored
                    }
                }
                if (givesWay(packageName, notification.postTimeMillis)) return PostedOutcome.Ignored
                val arrows = arrowsByPackage.getOrPut(packageName) {
                    ArrowRecognizer { arrowReferences(packageName) }
                }
                val arrow = if (reader.arrowDrawables.isEmpty()) ArrowRecognition.NoArrow else arrows.recognize(drawArrow())
                val name = (arrow as? ArrowRecognition.Known)?.match?.name
                val instruction = reader.read(notification.toNavigationNotification(name))
                    ?.copy(timestamp = notification.postTimeMillis, sourcePackage = packageName)
                    ?: return PostedOutcome.UnreadableNavigation(arrow, unreadableKeys.add(notification.key))
                if (!navigationBus.post(instruction, timesOff)) return PostedOutcome.Ignored
                activeNavigationKey = notification.key
                guidingApps[packageName] = notification.postTimeMillis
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

    private fun retireGuidance(packageName: String) {
        guidingApps.remove(packageName)
        activeNavigationKey = null
        navigationBus.post(null)
    }

    /** `true` while another app that started guiding after [packageName] is still at it. */
    private fun givesWay(packageName: String, postTimeMillis: Long): Boolean {
        val lastPost = guidingApps[packageName] ?: return false
        val (leader, leaderPost) = guidingApps.entries.last()
        if (leader == packageName) return false
        val silent = DefaultNavigationManager.APP_SILENT_MILLIS
        if (postTimeMillis - leaderPost < silent && postTimeMillis - lastPost < silent) {
            guidingApps[packageName] = postTimeMillis
            return true
        }
        guidingApps.remove(packageName)
        return false
    }

    /** Returns the route the removed notification had, for the listener's log. */
    fun onRemoved(notification: ListenedNotification<I, A>): NotificationRoute {
        val route = notification.route
        callBus.post(CallNotificationEvent.Removed(notification.key))
        unreadableKeys.remove(notification.key)
        when (route) {
            NotificationRoute.NAVIGATION -> if (activeNavigationKey == null || activeNavigationKey == notification.key) {
                retireGuidance(notification.packageName)
            } else if (guidingApps.keys.lastOrNull() != notification.packageName) {
                // It was giving way: if it guides again it starts anew.
                guidingApps.remove(notification.packageName)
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
        val (calls, others) = active.partition { it.route == NotificationRoute.CALL }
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
        activeNavigationKey = null
        navigationBus.post(null)
        messageBus.post(MessageNotificationEvent.ListenerDisconnected)
        callBus.post(CallNotificationEvent.ListenerDisconnected)
    }
}
