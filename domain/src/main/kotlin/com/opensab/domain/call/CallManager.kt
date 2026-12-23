package com.opensab.domain.call

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Publishes the live call state and holds the call's audio focus, and that is all it owns: the
 * PHONE bit of the status bar is lit on the cluster side from [activeCall] (`CallIndicator`).
 */
interface CallManager {

    /** Watched by `CallInterruptSource` to decide when the call page claims the screen. */
    val activeCall: StateFlow<CallInfo?>

    /**
     * It does not listen to the handlebar and does not post a modal. An incoming call reaches the
     * rider as a page on the interrupt stack, and **that page owns the press** — `SELECT` answers
     * and `BACK` rejects through `CallPageProvider.onInput`, like every other page in the engine.
     * A collector here would be a second owner of the same press, which is what made the cluster
     * answer a call the mirror had labelled "dismiss".
     */
    fun start(scope: CoroutineScope)

    fun stop()
}

/**
 * Single owner of the live call — its status, its identity, its timestamp and its audio focus. The
 * platform edge translates and posts; it never decides and never keeps state.
 *
 * It answers to two types on purpose. [CallManager] is what the engine watches and [TelecomAdapter]
 * is what the call page acts through, and they are the same object because the commands that came
 * with the notification live next to the state they act on: "which call is live" and "how to act on
 * it" cannot drift apart if nobody can hold one without the other.
 *
 * An answer is not taken as given because it was sent. While the same call goes on ringing the other way
 * of answering is tried, once, and then the rider is told through [CallInfo.answerFailed].
 *
 * @param notifications one instance per graph, built by `NotificationModule`.
 * @param phone the other way of answering, for the calls of the phone itself.
 * @param nowMillis injected so the suite can move it and watch the timestamp not move.
 */
class DefaultCallManager(
    private val notifications: CallNotificationBus,
    private val audioFocus: AudioFocus,
    private val phone: RingingCallAnswerer = NoRingingCallAnswerer,
    private val nowMillis: () -> Long = System::currentTimeMillis
) : CallManager, TelecomAdapter {

    /**
     * Identity starts at the notification key, which the platform keeps stable across RINGING and
     * ACTIVE. A repost of the same call is a `copy(...)` of the very same [CallInfo] and never a new
     * one, so `CallInterruptSource` re-emits one page instance for the whole call and the engine
     * tells pages apart by reference. [LiveCall.reposted] tells when a key has gone on to another
     * call. The timestamp is stamped once, when the call first appears, so an identical repost
     * produces an **equal** value and this flow stays quiet.
     */
    private val _activeCall = MutableStateFlow<CallInfo?>(null)
    override val activeCall: StateFlow<CallInfo?> = _activeCall.asStateFlow()
    override val currentCall: StateFlow<CallInfo?> get() = activeCall

    private var currentKey: String? = null
    private var current: LiveCall? = null
    private var lastId = 0L

    /**
     * The other calls still live, by key, oldest first: a second call takes the screen, and when it
     * goes the one under it comes back instead of the manager forgetting a call that is still on.
     */
    private val heldCalls = LinkedHashMap<String, LiveCall>()

    /**
     * @property keyIsShared a call has come in over another under this key. From then on a repost may
     *   be about either, or about a third.
     * @property covered the call this one came in over under the same key. Kept to recognise it if it
     *   comes back, and never to act on it: its handles are not in the notification any more.
     */
    private class LiveCall(
        val call: CallInfo,
        val commands: CallCommands,
        val notification: CallNotification,
        val keyIsShared: Boolean = false,
        val covered: LiveCall? = null
    ) {
        fun withAnswerFailed(failed: Boolean) =
            LiveCall(call.copy(answerFailed = failed), commands, notification, keyIsShared, covered)
    }

    /**
     * What this key is about now. **When in doubt, another call**: a press that gets lost can be made
     * again, and one that reaches somebody else cannot be taken back. Under a shared key another name or
     * number is another call, whatever its handles, and the same ones prove nothing: hidden callers
     * all look alike.
     */
    private fun LiveCall.reposted(parsed: CallInfo, event: CallNotificationEvent.Posted): LiveCall {
        val commands = event.commands
        val comesInOverIt = call.status == CallStatus.ACTIVE && parsed.status == CallStatus.RINGING
        val sameCaller = call.callerName == parsed.callerName && call.callerNumber == parsed.callerNumber
        val same = when {
            comesInOverIt -> null
            !keyIsShared -> this
            !sameCaller -> null
            // The covered one was up, and a call that is up does not go back to ringing.
            else -> listOfNotNull(this, covered.takeIf { parsed.status == CallStatus.ACTIVE })
                .singleOrNull { commands.hasSameHandlesAs(it.commands) }
        }
        return LiveCall(
            call = same?.call?.copy(
                callerName = parsed.callerName,
                callerNumber = parsed.callerNumber,
                status = parsed.status,
                answerFailed = same.call.answerFailed && parsed.status == CallStatus.RINGING
            ) ?: parsed.asNewCall(),
            commands = commands,
            notification = event.notification,
            keyIsShared = keyIsShared || comesInOverIt,
            covered = when {
                comesInOverIt -> this
                parsed.status == CallStatus.RINGING -> covered
                else -> null
            }
        )
    }

    private fun CallInfo.asNewCall() = copy(timestamp = nowMillis(), id = ++lastId)

    private var scope: CoroutineScope? = null
    private var answering: Answering? = null

    private class Answering(val call: CallIdentity, val job: Job)

    private var busJob: Job? = null
    private var focusJob: Job? = null

    /**
     * The audio focus of the live call, held for the span of the call and not of the page that
     * shows it: the rider dismisses the page while the call goes on, and the call ends while he is
     * looking at something else. That span is this class's — it is the span of [activeCall], the
     * same one the cluster lights the PHONE bit for — so the focus lives next to the call instead of
     * acquiring a second owner.
     */
    private var focusLease: AudioFocusLease? = null

    /** Whether a call is live as far as the focus is concerned; a denied request still counts. */
    private var focusAsked = false

    override fun start(scope: CoroutineScope) {
        stop()
        Log.i("Starting CallManager service")
        this.scope = scope

        busJob = scope.launch {
            notifications.events.collect { onEvent(it) }
        }

        // The music pauses for as long as a call is live. The cluster lights PHONE from this very
        // flow (`CallIndicator`), so the focus and the bit answer the same question and cannot
        // drift apart. `TRANSIENT` and not `MAY_DUCK`: a conversation the rider has to hold is not
        // something to talk over.
        focusJob = scope.launch {
            _activeCall.collect { call ->
                setCallAudioFocus(call != null)
            }
        }
    }

    override fun stop() {
        busJob?.cancel()
        busJob = null
        focusJob?.cancel()
        focusJob = null
        answering?.job?.cancel()
        answering = null
        scope = null
        forget()
        // The collector that owned the focus is gone, so the last release has to be explicit, and
        // without a coroutine: a manager that has stopped can never be asked to give the music back
        // later.
        setCallAudioFocus(false)
    }

    /** Idempotent on both edges: thirteen reposts of one call take the focus once. */
    private fun setCallAudioFocus(callIsLive: Boolean) {
        if (callIsLive == focusAsked) return
        focusAsked = callIsLive
        if (callIsLive) {
            focusLease = audioFocus.request(AudioFocusKind.TRANSIENT)
        } else {
            focusLease?.abandon()
            focusLease = null
        }
    }

    override fun acceptCall(shown: CallInfo) {
        if (stillOn(shown, "Answering")?.call?.status != CallStatus.RINGING) return
        val ongoing = answering?.takeIf { it.job.isActive }
        if (ongoing?.call == shown.identity) return
        ongoing?.job?.cancel()
        // Undispatched, so that the first try goes out with the press.
        val job = scope?.launch(start = CoroutineStart.UNDISPATCHED) { answer(shown) } ?: return
        answering = Answering(shown.identity, job)
    }

    /** Each way of answering once, and only for as long as that call rings. */
    private suspend fun answer(shown: CallInfo) {
        markAnswerFailed(shown, false)
        val pressed = ringing(shown)?.commands ?: return
        val tried = mutableSetOf<AnswerRoute>()
        while (true) {
            val route = routesFor(shown, pressed).firstOrNull { it !in tried } ?: break
            tried += route
            val sent = when (route) {
                AnswerRoute.NOTIFICATION -> pressed.answer()
                AnswerRoute.PHONE -> phone.answerRingingCall()
            }
            Log.i("Answer through %s sent=%s", route, sent)
            if (sent) delay(ANSWER_GRACE)
        }
        if (ringing(shown) == null) return
        Log.w("The call still rings after answering it")
        markAnswerFailed(shown, true)
    }

    /**
     * The ways of answering [shown] right now, best first, or none if it cannot be told to be the call that
     * was pressed. The notification's own button goes first, unless it has to open a screen: Android refuses
     * that to an app in the background and says nothing. The phone is out when another call may ring.
     *
     * **Neither way names a call.** The phone answers whatever rings, and so does the button of Google Dialer,
     * which is the same one for every call. So the notifications are read again, because the event that
     * ends this call may still be on its way here, and only the very post this call was last seen in will
     * do. A newer one is waited for: its event says whether it is this call or the next.
     *
     * What is left is the instant between that reading and the order. Android has no way to answer one
     * given call, so a call that ends and another that rings within it cannot be told apart.
     */
    private suspend fun routesFor(shown: CallInfo, pressed: CallCommands): List<AnswerRoute> {
        repeat(SHADE_READS) {
            val live = ringing(shown) ?: return emptyList()
            if (live.commands !== pressed && !live.commands.hasSameHandlesAs(pressed)) return emptyList()
            val up = notifications.readShade() ?: return listOf(AnswerRoute.NOTIFICATION)
            if (up.any { it.notification == live.notification && it.commands.hasSameHandlesAs(pressed) }) {
                return routesFor(live, isAlone = up.none { it.notification.key != live.notification.key && it.mayRing })
            }
            delay(SHADE_CATCH_UP)
        }
        return emptyList()
    }

    private fun routesFor(live: LiveCall, isAlone: Boolean): List<AnswerRoute> = when {
        !isAlone || !phone.canAnswerCallsOf(live.notification.packageName) -> listOf(AnswerRoute.NOTIFICATION)
        live.commands.answerOpensScreen -> listOf(AnswerRoute.PHONE, AnswerRoute.NOTIFICATION)
        else -> listOf(AnswerRoute.NOTIFICATION, AnswerRoute.PHONE)
    }

    /** Whatever does not say it is up already: a call without `CallStyle` does not say which it is. */
    private val CallNotificationEvent.Posted.mayRing: Boolean
        get() = CallNotificationParser.liveStatus(notification) != CallStatus.ACTIVE

    private enum class AnswerRoute { NOTIFICATION, PHONE }

    private fun ringing(shown: CallInfo): LiveCall? = find(shown)?.takeIf { it.call.status == CallStatus.RINGING }

    private fun markAnswerFailed(shown: CallInfo, failed: Boolean) {
        val live = ringing(shown)?.takeIf { it.call.answerFailed != failed } ?: return
        val marked = live.withAnswerFailed(failed)
        val key = currentKey
        if (live === current && key != null) {
            show(key, marked)
        } else {
            heldCalls.entries.firstOrNull { it.value === live }?.setValue(marked)
        }
    }

    /** Whoever turns a call down no longer wants it answered. */
    private fun stopAnswering(shown: CallInfo) {
        if (answering?.call == shown.identity) answering?.job?.cancel()
    }

    override fun rejectCall(shown: CallInfo) {
        stopAnswering(shown)
        val found = stillOn(shown, "Rejecting") ?: return
        // The notification of a call that is up no longer carries the means to decline it.
        if (found.call.status == CallStatus.ACTIVE) found.commands.disconnect() else found.commands.reject()
    }

    override fun endCall(shown: CallInfo) {
        stopAnswering(shown)
        stillOn(shown, "Hanging up")?.commands?.disconnect()
    }

    /** That very call as it is now, in front or under another one, or null if it is over. */
    private fun stillOn(shown: CallInfo, what: String): LiveCall? {
        val found = find(shown)
        if (found == null) Log.i("%s dropped: that call is over", what) else Log.i("%s the call", what)
        return found
    }

    private fun allLive(): List<LiveCall> = listOfNotNull(current) + heldCalls.values

    private fun find(shown: CallInfo): LiveCall? = allLive().firstOrNull { it.call.isSameCallAs(shown) }

    private fun onEvent(event: CallNotificationEvent) = when (event) {
        is CallNotificationEvent.Posted -> onPosted(event)
        is CallNotificationEvent.Removed -> onRemoved(event.key)
        CallNotificationEvent.ListenerDisconnected -> {
            Log.w("Notification listener disconnected, dropping the live call")
            forget()
        }
    }

    private fun onPosted(event: CallNotificationEvent.Posted) {
        val parsed = CallNotificationParser.parse(event.notification) ?: return
        val key = event.notification.key

        heldCalls[key]?.let { held ->
            heldCalls[key] = held.reposted(parsed, event)
            return
        }

        // The commands are refreshed on every repost even when the call did not move: `CallStyle`
        // swaps answer/decline for hangUp the moment the call is answered, so the newest
        // notification is the only one holding intents that still work.
        val previousKey = currentKey
        val previous = current
        if (key == previousKey && previous != null) {
            show(key, previous.reposted(parsed, event))
        } else {
            Log.d("Call from [redacted] (%s)", parsed.status)
            if (previousKey != null && previous != null) heldCalls[previousKey] = previous
            show(key, LiveCall(parsed.asNewCall(), event.commands, event.notification))
        }
    }

    private fun show(key: String, live: LiveCall) {
        currentKey = key
        current = live
        _activeCall.value = live.call
    }

    private fun onRemoved(key: String) {
        if (heldCalls.remove(key) != null) return
        if (key != currentKey) return
        Log.d("Call [redacted] is gone")
        val underneath = heldCalls.keys.lastOrNull() ?: return forget()
        val held = heldCalls.getValue(underneath)
        heldCalls.remove(underneath)
        show(underneath, held)
    }

    private fun forget() {
        currentKey = null
        current = null
        heldCalls.clear()
        _activeCall.value = null
    }

    private companion object {
        /** Google Dialer takes up to a second and a half to say it was answered. */
        val ANSWER_GRACE = 2500.milliseconds

        /** Half a second in all for an event already on its way to arrive. */
        const val SHADE_READS = 10
        val SHADE_CATCH_UP = 50.milliseconds
    }
}
