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
 * of answering is tried, once, and then the rider is told through [CallInfo.answerFailed]. The same goes for
 * turning it down and [CallInfo.endFailed].
 *
 * Nor is a call of the phone taken to be up because its notification says so: some phones post the one that
 * rings, the one dialled and the one being talked on all alike. The phone's audio tells them apart, see [review].
 *
 * @param notifications one instance per graph, built by `NotificationModule`.
 * @param phone the other way of answering and of ending, for the calls of the phone itself.
 * @param nowMillis injected so the suite can move it and watch the timestamp not move.
 */
class DefaultCallManager(
    private val notifications: CallNotificationBus,
    private val audioFocus: AudioFocus,
    private val phone: PhoneCalls = NoPhoneCalls,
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
     * @property wasUp it is known to have been up, and not only because its notification says so.
     * @property changedHands somebody else has shown under this key since it was up, so that this one
     *   notification may stand for two calls.
     */
    private class LiveCall(
        val call: CallInfo,
        val posted: CallNotificationEvent.Posted,
        val keyIsShared: Boolean = false,
        val covered: LiveCall? = null,
        val wasUp: Boolean = false,
        val changedHands: Boolean = false
    ) {
        val commands: CallCommands get() = posted.commands

        /** A call of the phone that its notification gives as up, which nothing has confirmed. */
        val isUnsure: Boolean get() = posted.saysThePhoneIsInACall && !wasUp

        /** It rings, and its notification says otherwise. */
        val ringsUnsaid: Boolean get() = isUnsure && call.status == CallStatus.RINGING

        fun with(call: CallInfo = this.call, wasUp: Boolean = this.wasUp) =
            LiveCall(call, posted, keyIsShared, covered, wasUp, changedHands)
    }

    /**
     * What this key is about now. **When in doubt, another call**: a press that gets lost can be made
     * again, and one that reaches somebody else cannot be taken back. Under a shared key another name or
     * number is another call, whatever its handles, and the same ones prove nothing: hidden callers
     * all look alike.
     */
    private fun LiveCall.reposted(parsed: CallInfo, event: CallNotificationEvent.Posted): LiveCall {
        val commands = event.commands
        val comesInOverIt = call.status == CallStatus.ACTIVE && parsed.status == CallStatus.RINGING &&
            !(isUnsure && audio != CallAudio.UNKNOWN)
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
                answerFailed = same.call.answerFailed && parsed.status == CallStatus.RINGING &&
                    event.isTheCallOf(same.posted) != Sameness.ANOTHER,
                endFailed = same.call.endFailed && parsed.status == same.call.status &&
                    event.isTheCallOf(same.posted) != Sameness.ANOTHER
            ) ?: parsed.asNewCall(),
            posted = event,
            keyIsShared = keyIsShared || comesInOverIt,
            covered = when {
                comesInOverIt -> this
                parsed.status == CallStatus.RINGING -> covered
                else -> null
            },
            // One that said it was ringing and now says it is up has been answered.
            wasUp = same != null && parsed.status == CallStatus.ACTIVE &&
                (same.wasUp || same.call.status == CallStatus.RINGING),
            changedHands = changedHands || (wasUp && !sameCaller)
        )
    }

    private fun CallInfo.asNewCall() = copy(timestamp = nowMillis(), id = ++lastId)

    private var scope: CoroutineScope? = null
    private var answering: Answering? = null

    private class Answering(val call: CallIdentity, val job: Job)

    /** The call being turned down. [checksFirst] if the notifications are read before each order. */
    private class Ending(val call: CallIdentity, val checksFirst: Boolean, val job: Job)

    private var ending: Ending? = null

    /** The last thing the phone said about its audio. */
    private var audio = CallAudio.UNKNOWN
    private var audioJob: Job? = null

    /**
     * Whether the audio went to the calls that are up under this session. If not, there may be more of them
     * than the notifications show.
     */
    private var sawCallsBegin = false

    /** Waiting to see whether the audio is taken for the call under this id. */
    private var settling: Pair<Long, Job>? = null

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

        audioJob = scope.launch {
            phone.audio.collect {
                sawCallsBegin = it == CallAudio.IN_CALL && (sawCallsBegin || audio != CallAudio.UNKNOWN)
                audio = it
                review()
            }
        }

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
        audioJob?.cancel()
        audioJob = null
        audio = CallAudio.UNKNOWN
        sawCallsBegin = false
        answering?.job?.cancel()
        answering = null
        ending?.job?.cancel()
        ending = null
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
        if (ending?.call == shown.identity) ending?.job?.cancel()
        // Undispatched, so that the post compared is the one pressed.
        val job = scope?.launch(start = CoroutineStart.UNDISPATCHED) { answer(shown) } ?: return
        answering = Answering(shown.identity, job)
    }

    /**
     * Each way of answering once, and only while it is certain that what rings is the call that was pressed.
     *
     * **Neither way names a call.** The phone answers whatever rings, and so does the button of Google Dialer,
     * which is the same one for every call. So before each try the notifications are read again, because the
     * event that ends this call may still be on its way here, and what is up is compared with the post that
     * was pressed and not with the last one seen, which may be the next call's. In doubt nothing is sent, and
     * the rider can press again on what is then on the screen.
     *
     * What is left is the instant between that reading and the order. Android has no way to answer one
     * given call, so a call that ends and another that rings within it cannot be told apart.
     */
    private suspend fun answer(shown: CallInfo) {
        mark(shown)
        val pressed = ringing(shown)?.posted ?: return
        val tried = mutableSetOf<AnswerRoute>()
        while (true) {
            val mayUsePhone = phone.mayActOnCallsOf(pressed.notification.packageName)
            val up = notifications.readShade()
            // Turning it down cancels this job; anything else that happened meanwhile shows here.
            val unsaid = (ringing(shown) ?: return).ringsUnsaid
            val same = up.samenessOf(pressed)
            if (same == Sameness.ANOTHER) return
            if (up == null || same == Sameness.UNKNOWN) break
            if (unsaid) {
                val now = up.first { it.notification.key == pressed.notification.key }.notification.audio
                // Answered already, on the phone or on the headset.
                if (now == CallAudio.IN_CALL) return
                if (now != CallAudio.RINGTONE && now != CallAudio.NORMAL) break
            }
            val isAlone = up.none { it.notification.key != pressed.notification.key && (unsaid || it.mayRing) }
            val route = routesFor(pressed, mayUsePhone && isAlone).firstOrNull { it !in tried } ?: break
            tried += route
            val sent = when (route) {
                AnswerRoute.NOTIFICATION -> pressed.commands.answer()
                AnswerRoute.PHONE -> phone.answerRingingCall()
            }
            Log.i("Answer through %s sent=%s", route, sent)
            if (sent) delay(ORDER_GRACE)
        }
        if (ringing(shown)?.posted?.isTheCallOf(pressed) in setOf(null, Sameness.ANOTHER)) return
        Log.w("The call still rings and was not answered")
        mark(shown, answerFailed = true)
    }

    /** What the notifications say now about the call of [pressed], which is not in them if it is over. */
    private fun List<CallNotificationEvent.Posted>?.samenessOf(pressed: CallNotificationEvent.Posted): Sameness = when {
        this == null -> Sameness.UNKNOWN
        else -> find { it.notification.key == pressed.notification.key }?.isTheCallOf(pressed) ?: Sameness.ANOTHER
    }

    /**
     * Best first. The notification's own button goes first, unless it has to open a screen: Android refuses
     * that to an app in the background and says nothing.
     */
    private fun routesFor(pressed: CallNotificationEvent.Posted, mayUsePhone: Boolean): List<AnswerRoute> = when {
        !mayUsePhone -> listOf(AnswerRoute.NOTIFICATION)
        pressed.commands.answerOpensScreen -> listOf(AnswerRoute.PHONE, AnswerRoute.NOTIFICATION)
        else -> listOf(AnswerRoute.NOTIFICATION, AnswerRoute.PHONE)
    }

    private enum class Sameness { SAME, UNKNOWN, ANOTHER }

    /**
     * Whether this post is about the call of [pressed]. The very same post is; a later one only if
     * something says who calls and it is still them. Two hidden callers look alike, buttons included.
     */
    private fun CallNotificationEvent.Posted.isTheCallOf(pressed: CallNotificationEvent.Posted): Sameness {
        val before = CallNotificationParser.parse(pressed.notification)
        val now = CallNotificationParser.parse(notification)
        val caller = CallNotificationParser.callerOf(notification)
        val sameButtons = commands === pressed.commands || commands.hasSameHandlesAs(pressed.commands) ||
            (!commands.hasHandles && !pressed.commands.hasHandles)
        return when {
            sameButtons && notification.copy(audio = pressed.notification.audio) == pressed.notification -> Sameness.SAME
            now == null || (now.status == CallStatus.ACTIVE && before?.status != CallStatus.ACTIVE) -> Sameness.ANOTHER
            now.callerName != before?.callerName || caller != CallNotificationParser.callerOf(pressed.notification) -> Sameness.ANOTHER
            now.status != before?.status -> Sameness.UNKNOWN
            caller != null && sameButtons -> Sameness.SAME
            caller != null || sameButtons -> Sameness.UNKNOWN
            else -> Sameness.ANOTHER
        }
    }

    /** Whatever does not say it is up already: a call without `CallStyle` does not say which it is. */
    private val CallNotificationEvent.Posted.mayRing: Boolean
        get() = CallNotificationParser.liveStatus(notification) != CallStatus.ACTIVE

    private enum class AnswerRoute { NOTIFICATION, PHONE }

    private fun ringing(shown: CallInfo): LiveCall? = find(shown)?.takeIf { it.call.status == CallStatus.RINGING }

    /** Only the last press counts, so that one failure takes the place of the other. */
    private fun mark(shown: CallInfo, answerFailed: Boolean = false, endFailed: Boolean = false) {
        val live = find(shown) ?: return
        if (live.call.answerFailed == answerFailed && live.call.endFailed == endFailed) return
        replace(live, live.with(live.call.copy(answerFailed = answerFailed, endFailed = endFailed)))
    }

    private fun replace(live: LiveCall, by: LiveCall) {
        val key = currentKey
        if (live === current && key != null) {
            show(key, by)
        } else {
            heldCalls.entries.firstOrNull { it.value === live }?.setValue(by)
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
        turnDown(shown, found, hangsUp = found.call.status == CallStatus.ACTIVE || found.ringsUnsaid)
    }

    override fun endCall(shown: CallInfo) {
        stopAnswering(shown)
        turnDown(shown, stillOn(shown, "Hanging up") ?: return, hangsUp = true)
    }

    /**
     * The button of the notification at once, if it is the one for what the call is doing. Otherwise the
     * phone itself, checking first. Whoever pressed is told if the call goes on.
     */
    private fun turnDown(shown: CallInfo, found: LiveCall, hangsUp: Boolean) {
        val scope = scope
        val pressed = found.posted
        // A button to hang up is not known to do anything to a call that rings.
        val isUnsure = found.isUnsure && audio in setOf(CallAudio.NORMAL, CallAudio.RINGTONE)
        if (scope == null || (hangsUp && !found.ringsUnsaid && found.call.status == CallStatus.RINGING)) {
            pressed.pressOwn(hangsUp)
            return
        }
        val before = ending?.takeIf { it.job.isActive && it.call == shown.identity }
        if (before?.checksFirst == true && (isUnsure || !pressed.hasOwn(hangsUp))) return
        ending?.job?.cancel()
        mark(shown)
        val hasButton = pressed.hasOwn(hangsUp)
        val isSent = !isUnsure && hasButton && pressed.pressOwn(hangsUp)
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (isSent) {
                delay(ORDER_GRACE)
            } else if (!endChecking(shown, pressed, hangsUp, hasButton && isUnsure)) {
                return@launch
            }
            if (find(shown)?.posted?.isTheCallOf(pressed) in setOf(null, Sameness.ANOTHER)) return@launch
            Log.w("The call goes on and was not ended")
            mark(shown, endFailed = true)
        }
        ending = Ending(shown.identity, checksFirst = !isSent, job)
    }

    private fun CallNotificationEvent.Posted.hasOwn(hangsUp: Boolean): Boolean =
        if (hangsUp) commands.canDisconnect else commands.canReject

    private fun CallNotificationEvent.Posted.pressOwn(hangsUp: Boolean): Boolean =
        if (hangsUp) commands.disconnect() else commands.reject()

    /**
     * As in [answer]: the phone ends a call without being told which, so the notifications are read again
     * before each order, and it is only asked when this is the only call there is, of any app.
     *
     * @return whether that call may still be there. If it is over or another has taken its place, nothing failed.
     */
    private suspend fun endChecking(
        shown: CallInfo,
        pressed: CallNotificationEvent.Posted,
        hangsUp: Boolean,
        mayUseButton: Boolean
    ): Boolean {
        val left = mutableListOf(AnswerRoute.PHONE)
        if (mayUseButton) left += AnswerRoute.NOTIFICATION
        while (left.isNotEmpty()) {
            val mayUsePhone = phone.mayActOnCallsOf(pressed.notification.packageName)
            val up = notifications.readShade()
            val live = find(shown) ?: return false
            val same = up.samenessOf(pressed)
            if (same == Sameness.ANOTHER) return false
            if (up == null || same == Sameness.UNKNOWN) return true
            val isAlone = up.none { it.notification.key != pressed.notification.key } && !live.changedHands && noOtherIsUp
            val route = left.removeAt(0)
            val sent = when (route) {
                AnswerRoute.PHONE -> mayUsePhone && isAlone && phone.endCall()
                AnswerRoute.NOTIFICATION -> pressed.pressOwn(hangsUp)
            }
            Log.i("End through %s sent=%s", route, sent)
            if (sent) delay(ORDER_GRACE)
        }
        return true
    }

    /** That very call as it is now, in front or under another one, or null if it is over. */
    private fun stillOn(shown: CallInfo, what: String): LiveCall? {
        val found = find(shown)
        if (found == null) Log.i("%s dropped: that call is over", what) else Log.i("%s the call", what)
        return found
    }

    private fun allLive(): List<LiveCall> = listOfNotNull(current) + heldCalls.values

    private fun find(shown: CallInfo): LiveCall? = allLive().firstOrNull { it.call.isSameCallAs(shown) }

    private val noOtherIsUp: Boolean
        get() = when (audio) {
            CallAudio.NORMAL, CallAudio.RINGTONE -> true
            CallAudio.IN_CALL -> sawCallsBegin
            CallAudio.UNKNOWN, CallAudio.COMMUNICATION, CallAudio.OTHER -> false
        }

    private fun onEvent(event: CallNotificationEvent) {
        when (event) {
            is CallNotificationEvent.Posted -> onPosted(event)
            is CallNotificationEvent.Removed -> onRemoved(event.key)
            CallNotificationEvent.ListenerDisconnected -> {
                Log.w("Notification listener disconnected, dropping the live call")
                forget()
            }
        }
        // When a call goes, the audio may still be the one it had.
        if (event !is CallNotificationEvent.Removed || audio != CallAudio.IN_CALL) review()
    }

    /**
     * Tells whether a call of the phone that its notification gives as up is up, or rings.
     *
     * Telecom takes the audio for a call from the moment it is dialled or answered, and rings with it. So
     * a call that has not had it and is there while the phone rings is the one that rings, if it is the only
     * one that can be and nothing else says it rings. A phone in silence rings without touching the audio:
     * then it is the call for which it has not been taken in [AUDIO_GRACE].
     *
     * It is taken as ringing until the audio goes to a call, and once up it never rings again. While another
     * call is up the audio says nothing about this one, and it stays as its notification has it.
     */
    private fun review() {
        val ofThePhone = allLive().filter { it.posted.saysThePhoneIsInACall }
        val unsure = ofThePhone.filter { !it.wasUp }
        val candidate = unsure.singleOrNull()
            ?.takeIf { allLive().none { CallNotificationParser.liveStatus(it.posted.notification) == CallStatus.RINGING } }
        if (audio != CallAudio.NORMAL || candidate?.call?.status != CallStatus.ACTIVE || settling?.first != candidate.call.id) {
            settling?.second?.cancel()
            settling = null
        }
        when (audio) {
            CallAudio.IN_CALL -> unsure.forEach { it.takeAsUp(isKnown = ofThePhone.size == 1) }
            CallAudio.COMMUNICATION -> unsure.filter { it.ringsUnsaid }.forEach { it.takeAsUp(isKnown = true) }
            CallAudio.RINGTONE -> candidate?.takeAsRinging()
            CallAudio.NORMAL -> if (candidate != null && candidate.call.status == CallStatus.ACTIVE && settling == null) {
                val job = scope?.launch {
                    delay(AUDIO_GRACE)
                    settling = null
                    allLive().firstOrNull { it.call.id == candidate.call.id }?.takeAsRinging()
                }
                settling = job?.let { candidate.call.id to it }
            }
            CallAudio.UNKNOWN, CallAudio.OTHER -> Unit
        }
    }

    private fun LiveCall.takeAsRinging() {
        if (!isUnsure || call.status == CallStatus.RINGING) return
        Log.i("The call rings although its notification says it is up (audio=%s)", audio)
        replace(this, with(call.copy(status = CallStatus.RINGING, answerFailed = false, endFailed = false)))
    }

    private fun LiveCall.takeAsUp(isKnown: Boolean) {
        if (!isKnown && call.status == CallStatus.ACTIVE) return
        val asUp = when (call.status) {
            CallStatus.ACTIVE -> call
            else -> call.copy(status = CallStatus.ACTIVE, answerFailed = false, endFailed = false)
        }
        replace(this, with(asUp, wasUp = isKnown))
    }

    private fun onPosted(event: CallNotificationEvent.Posted) {
        val said = CallNotificationParser.parse(event.notification) ?: return
        val key = event.notification.key
        val before = heldCalls[key] ?: current.takeIf { key == currentKey }
        val ringsOn = before?.ringsUnsaid == true && event.saysThePhoneIsInACall
        val parsed = if (ringsOn) said.copy(status = CallStatus.RINGING) else said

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
            show(key, LiveCall(parsed.asNewCall(), event))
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
        val ORDER_GRACE = 2500.milliseconds

        /** Telecom takes the audio of a dialled call before its notification is even up. */
        val AUDIO_GRACE = 1000.milliseconds
    }
}

private val CallNotificationEvent.Posted.saysThePhoneIsInACall: Boolean
    get() = notification.isOfThePhone && CallNotificationParser.liveStatus(notification) == CallStatus.ACTIVE
