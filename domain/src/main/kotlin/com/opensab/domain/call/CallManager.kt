package com.opensab.domain.call

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
 * @param notifications one instance per graph, built by `NotificationModule`.
 * @param nowMillis injected so the suite can move it and watch the timestamp not move.
 */
class DefaultCallManager(
    private val notifications: CallNotificationBus,
    private val audioFocus: AudioFocus,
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
        val keyIsShared: Boolean = false,
        val covered: LiveCall? = null
    )

    /**
     * What this key is about now. **When in doubt, another call**: a press that gets lost can be made
     * again, and one that reaches somebody else cannot be taken back. Under a shared key another name or
     * number is another call, whatever its handles, and the same ones prove nothing: hidden callers
     * all look alike.
     */
    private fun LiveCall.reposted(parsed: CallInfo, commands: CallCommands): LiveCall {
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
                status = parsed.status
            ) ?: parsed.asNewCall(),
            commands = commands,
            keyIsShared = keyIsShared || comesInOverIt,
            covered = when {
                comesInOverIt -> this
                parsed.status == CallStatus.RINGING -> covered
                else -> null
            }
        )
    }

    private fun CallInfo.asNewCall() = copy(timestamp = nowMillis(), id = ++lastId)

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
        stillOn(shown, "Answering")?.takeIf { it.call.status == CallStatus.RINGING }?.commands?.answer()
    }

    override fun rejectCall(shown: CallInfo) {
        val found = stillOn(shown, "Rejecting") ?: return
        // The notification of a call that is up no longer carries the means to decline it.
        if (found.call.status == CallStatus.ACTIVE) found.commands.disconnect() else found.commands.reject()
    }

    override fun endCall(shown: CallInfo) {
        stillOn(shown, "Hanging up")?.commands?.disconnect()
    }

    /** That very call as it is now, in front or under another one, or null if it is over. */
    private fun stillOn(shown: CallInfo, what: String): LiveCall? {
        val found = (listOfNotNull(current) + heldCalls.values).firstOrNull { it.call.isSameCallAs(shown) }
        if (found == null) Log.i("%s dropped: that call is over", what) else Log.i("%s the call", what)
        return found
    }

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
            heldCalls[key] = held.reposted(parsed, event.commands)
            return
        }

        // The commands are refreshed on every repost even when the call did not move: `CallStyle`
        // swaps answer/decline for hangUp the moment the call is answered, so the newest
        // notification is the only one holding intents that still work.
        val previousKey = currentKey
        val previous = current
        if (key == previousKey && previous != null) {
            show(key, previous.reposted(parsed, event.commands))
        } else {
            Log.d("Call from [redacted] (%s)", parsed.status)
            if (previousKey != null && previous != null) heldCalls[previousKey] = previous
            show(key, LiveCall(parsed.asNewCall(), event.commands))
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
}
