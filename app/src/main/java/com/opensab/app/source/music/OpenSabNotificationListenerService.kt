package com.opensab.app.source.music

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.os.BundleCompat
import com.opensab.app.di.InterceptGpsNotifications
import com.opensab.app.R
import com.opensab.app.source.backgroundActivityStartOptions
import com.opensab.app.source.call.AndroidPhoneCalls
import com.opensab.app.source.nav.MapsArrowCatalog
import com.opensab.app.source.nav.NavigationAppTexts
import com.opensab.app.source.text.ClusterContext
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallShade
import com.opensab.domain.message.HistoricMessage
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.nav.ArrowBits
import com.opensab.domain.nav.ArrowRecognition
import com.opensab.domain.nav.IconPixels
import com.opensab.domain.nav.NavigationAppView
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.notifications.GuidanceOrder
import com.opensab.domain.notifications.ListenedNotification
import com.opensab.domain.notifications.NotificationAction
import com.opensab.domain.notifications.NotificationDispatcher
import com.opensab.domain.notifications.NotificationPerson
import com.opensab.domain.notifications.NotificationRoute
import com.opensab.domain.notifications.PostedOutcome
import com.opensab.domain.notifications.ReplyInput
import com.opensab.domain.notifications.textInputsOf
import com.opensab.logging.Log
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * Translates [StatusBarNotification]s into [ListenedNotification]s and hands them to
 * [NotificationDispatcher], which decides where each one goes. This class translates and logs; the
 * lines stay here because the log tag is the class that wrote them, and field greps count on it.
 *
 * Android instantiates this service, so the buses arrive by field injection instead of constructor.
 */
@AndroidEntryPoint
class OpenSabNotificationListenerService : NotificationListenerService() {

    @Inject
    lateinit var callBus: CallNotificationBus

    @Inject
    lateinit var messageBus: MessageNotificationBus

    @Inject
    lateinit var navigationBus: NavigationNotificationBus

    @Inject
    lateinit var guidanceOrder: GuidanceOrder

    @Inject
    lateinit var arrowCatalog: MapsArrowCatalog

    @Inject
    lateinit var navigationTexts: NavigationAppTexts

    /** What the cluster is going to show has to be in its language, and not in the one of the app. */
    @Inject
    lateinit var clusterContext: ClusterContext

    @Inject
    lateinit var phoneCalls: AndroidPhoneCalls

    @Inject
    lateinit var link: NotificationListenerLink

    @Inject
    @InterceptGpsNotifications
    lateinit var interceptGps: StateFlow<Boolean>

    /** Owned here, one per service instance: it holds the unknown-arrow run between notifications. */
    private val dispatcher by lazy {
        NotificationDispatcher<PendingIntent, NotificationCompat.Action>(
            callBus = callBus,
            messageBus = messageBus,
            navigationBus = navigationBus,
            arrowReferences = arrowCatalog::references,
            interceptNavigation = { interceptGps.value },
            sendIntent = { it.sendFromBackground() },
            opensScreen = { it.opensScreen },
            isOfThePhone = phoneCalls::isOfThePhone,
            callAudio = phoneCalls::audioNow,
            guidanceOrder = guidanceOrder,
            fireStop = { it.actionIntent?.sendFromBackground() },
            sendReply = ::sendReply
        )
    }

    /** Read again from the system at each press; anything that goes wrong is a shade that cannot be read. */
    private val shade = CallShade {
        try {
            activeNotifications?.let { active -> dispatcher.callsIn(active.asSequence().mapNotNull { it.toListened() }) }
        } catch (e: Exception) {
            Log.w("The calls that are up cannot be read (%s)", e.javaClass.simpleName)
            null
        }
    }

    override fun onListenerConnected() {
        link.onConnected(this)
        callBus.shade = shade
        try {
            val active = activeNotifications.orEmpty().associateBy { it.key }
            dispatcher.onListenerConnected(active.values.asSequence().mapNotNull { it.toListened() }) { active[it.key]?.drawArrow() }
        } catch (_: SecurityException) {
            Log.w("Cannot restore calls and guidance after listener reconnect")
            // An app that may be gone must not hold back the others.
            guidanceOrder.clear()
        }
        Log.i("Notification listener connected: media and navigation access available")
    }

    override fun onListenerDisconnected() {
        Log.w("Notification listener disconnected: media, navigation, message and call access lost")
        if (callBus.shade === shade) callBus.shade = null
        dispatcher.onListenerDisconnected()
        link.onDisconnected(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val listened = sbn?.toListened() ?: return
        dispatcher.describeCall(listened)?.let {
            Log.d("Call notification from %s: %s, key=[redacted]", listened.packageName, it)
        }
        when (val outcome = dispatcher.onPosted(listened) { sbn.drawArrow() }) {
            is PostedOutcome.Navigation -> {
                logUnknownArrow(listened.packageName, outcome.arrow)
                logNavigation(listened.packageName, outcome)
            }

            is PostedOutcome.UnreadableNavigation -> {
                logUnknownArrow(listened.packageName, outcome.arrow)
                if (outcome.firstForKey) {
                    Log.w(
                        "Navigation notification unreadable, keeping the last maneuver: package=%s, key=[redacted]",
                        listened.packageName
                    )
                }
            }

            PostedOutcome.Call, PostedOutcome.Message, PostedOutcome.Ignored -> Unit
        }
    }

    private fun logUnknownArrow(packageName: String, arrow: ArrowRecognition) {
        if (arrow is ArrowRecognition.Unknown) {
            Log.w(
                "%s arrow unknown, nearest %s at %s bits:\n%s",
                MapsArrowCatalog.labelFor(packageName), arrow.nearest?.name, arrow.nearest?.distance, arrow.bits
            )
        }
    }

    private fun logNavigation(pkg: String, outcome: PostedOutcome.Navigation) {
        val arrow = outcome.arrow
        val label = MapsArrowCatalog.labelFor(pkg)
        val instruction = outcome.instruction
        Log.d("Parsed navigation maneuver from $pkg: ${instruction.maneuver}")
        if (arrow is ArrowRecognition.Known) {
            Log.d("%s arrow %s at %d bits read as %s", label, arrow.match.name, arrow.match.distance, instruction.maneuver)
        } else {
            Log.d("%s arrow none read as %s", label, instruction.maneuver)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val listened = sbn?.toListened() ?: return
        val pkg = listened.packageName
        val route = dispatcher.onRemoved(listened)
        if (route != NotificationRoute.IGNORE) {
            Log.d("Notification removed for %s: route=%s, key=[redacted]", pkg, route)
        }
        when (route) {
            NotificationRoute.NAVIGATION -> Log.d("Navigation notification removed for $pkg")
            NotificationRoute.MESSAGE -> Log.d("Message notification removed for $pkg")
            NotificationRoute.CALL, NotificationRoute.IGNORE -> Unit
        }
    }

    private fun StatusBarNotification.toListened(): ListenedNotification<PendingIntent, NotificationCompat.Action>? {
        val pkg = packageName ?: return null
        val notification = this.notification
        val extras = notification?.extras
        val flags = notification?.flags ?: 0
        val style = notification?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }

        return ListenedNotification(
            key = key,
            packageName = pkg,
            postTimeMillis = postTime,
            category = notification?.category,
            template = extras?.getString(EXTRA_TEMPLATE),
            isGroupSummary = flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isOngoing = flags and Notification.FLAG_ONGOING_EVENT != 0,
            isForegroundService = flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
            texts = ListenedNotification.TEXT_EXTRAS
                .mapNotNull { name -> extras?.getCharSequence(name)?.let { name to it.toString() } }
                .toMap(),
            ints = ListenedNotification.INT_EXTRAS
                .mapNotNull { name -> extras?.takeIf { it.containsKey(name) }?.let { name to it.getInt(name) } }
                .toMap(),
            callPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Api28Impl.extractPerson(extras) else null,
            answerIntent = extras?.pendingIntent(EXTRA_ANSWER_INTENT),
            declineIntent = extras?.pendingIntent(EXTRA_DECLINE_INTENT),
            hangUpIntent = extras?.pendingIntent(EXTRA_HANG_UP_INTENT),
            conversationTitle = style?.conversationTitle?.toString(),
            isGroupConversation = style?.isGroupConversation == true,
            messages = style?.messages.orEmpty().map { message ->
                HistoricMessage(
                    sender = message.person?.name?.toString(),
                    text = message.text?.toString().orEmpty(),
                    timestampMillis = message.timestamp
                )
            },
            actions = notification?.let(::actionsOf).orEmpty(),
            navigationApp = ViewOf(this)
        )
    }

    private fun actionsOf(notification: Notification): List<NotificationAction<NotificationCompat.Action>> =
        (0 until NotificationCompat.getActionCount(notification))
            .mapNotNull { NotificationCompat.getAction(notification, it) }
            .map { action ->
                NotificationAction(
                    handle = action,
                    semanticAction = action.semanticAction,
                    acceptsFreeFormInput = action.remoteInputs?.any { it.allowFreeFormInput } == true,
                    hasIntent = action.actionIntent != null,
                    title = action.title?.toString()
                )
            }

    @RequiresApi(Build.VERSION_CODES.P)
    private object Api28Impl {
        @JvmStatic
        fun extractPerson(extras: Bundle?): NotificationPerson? {
            val person = extras?.let {
                BundleCompat.getParcelable(it, EXTRA_CALL_PERSON, Person::class.java)
            } ?: return null
            return NotificationPerson(name = person.name?.toString(), uri = person.uri)
        }
    }

    private fun Bundle.pendingIntent(key: String): PendingIntent? =
        BundleCompat.getParcelable(this, key, PendingIntent::class.java)

    private fun sendReply(packageName: String, target: NotificationCompat.Action, text: String): Boolean {
        val inputs = textInputsOf(
            target.remoteInputs.orEmpty().map {
                ReplyInput(
                    handle = it,
                    resultKey = it.resultKey,
                    allowFreeFormInput = it.allowFreeFormInput,
                    choices = it.choices.orEmpty().map(CharSequence::toString)
                )
            }
        ).toTypedArray()
        if (inputs.isEmpty()) {
            Log.w("Reply action of %s takes no free-form input, nothing sent", packageName)
            return false
        }
        val results = Bundle()
        inputs.forEach { results.putCharSequence(it.resultKey, text) }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, results)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        target.actionIntent?.sendFromBackground(intent)
        return true
    }

    private val PendingIntent.opensScreen: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isActivity

    /** Another app's button, which for some opens a screen: without the options Android drops it. */
    private fun PendingIntent.sendFromBackground(fillIn: Intent? = null) =
        send(this@OpenSabNotificationListenerService, 0, fillIn, null, null, null, if (opensScreen) backgroundActivityStartOptions() else null)

    /** Asked only by the readers that need it, so a notification of any other app costs nothing here. */
    private inner class ViewOf(private val posted: StatusBarNotification) : NavigationAppView {
        override val languages: List<Map<String, String>>
            get() = navigationTexts.languages(posted.packageName) { dispatcher.readAgain(posted.packageName) }
        override val offRoute: String get() = clusterContext.current().getString(R.string.gpx_route_off)
        override fun icon(): IconPixels? = posted.drawIcon(arrowCatalog::pixelsOf)
    }

    private fun StatusBarNotification.drawArrow(): ArrowBits? = drawIcon(arrowCatalog::arrowOf)

    /** The large icon through [draw], or `null`; a drawing that throws is logged and read as no arrow. */
    private fun <T : Any> StatusBarNotification.drawIcon(draw: (Drawable) -> T?): T? = try {
        notification?.getLargeIcon()?.loadDrawable(this@OpenSabNotificationListenerService)?.let(draw)
    } catch (e: Exception) {
        Log.w(e, "%s arrow could not be drawn", MapsArrowCatalog.labelFor(packageName))
        null
    }

    private companion object {
        const val EXTRA_TEMPLATE = "android.template"
        const val EXTRA_CALL_PERSON = "android.callPerson"
        const val EXTRA_ANSWER_INTENT = "android.answerIntent"
        const val EXTRA_DECLINE_INTENT = "android.declineIntent"
        const val EXTRA_HANG_UP_INTENT = "android.hangUpIntent"
    }
}
