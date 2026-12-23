package com.opensab.cluster.safety

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.logging.Log
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What the voice of a crash alert can say. Each is true when it is chosen, and no more than what is known. */
sealed interface CrashPhrase {
    /** What happened and how to cancel, which without [handlebarHeard] can only be done on the phone. */
    data class Started(val handlebarHeard: Boolean, val isSimulation: Boolean) : CrashPhrase
    data class SecondsLeft(val seconds: Int) : CrashPhrase
    data object Cancelled : CrashPhrase

    /** A test that ended, by itself or cancelled. It sent nothing. */
    data object TestOver : CrashPhrase
    data object Sent : CrashPhrase

    /** No more tries. */
    data object NotSent : CrashPhrase
    data object WillRetry : CrashPhrase
    data object Unconfirmed : CrashPhrase
}

/** A speech engine for one alert. Any call may hang for ever, with no way to cancel it. */
interface CrashVoiceEngine : SpeechSynthesizer {
    /** Lets it go for good. */
    fun release()
}

/**
 * Says a crash alert aloud, over its beeps. It is there however quiet the guided voice is set, during a
 * call too: a rider who does not know that an SOS is about to go cannot stop it, and what the other
 * side of the call may hear does no harm.
 *
 * **It only watches.** The countdown, the SMS and the cancellation do not know that it exists, so
 * nothing here can delay or stop them: an engine that fails, is missing or never answers leaves the
 * beeps as they were.
 *
 * **A second starts to be said while it is the one on screen**, or not at all, however late this gets to
 * know of it. There are three at most, clear of the last three beeps: one after the first phrase, ten and five.
 *
 * **Nothing waits for the engine to come back.** Every call to it is a job of its own on [engineScope],
 * which must not share its threads with the alert, and one that does not stop when told is left behind
 * with its engine. So the music always comes back, and the next phrase and the next alert are heard.
 *
 * One limit: an alert cancelled before this has seen it at all is not said to be cancelled.
 *
 * [hushOthers] cuts what a page is saying.
 */
class CrashAlertVoice(
    private val alert: StateFlow<AlertSnapshot>,
    private val handlebarHeard: () -> Boolean,
    private val words: (CrashPhrase) -> String,
    private val newEngine: () -> CrashVoiceEngine,
    private val audioFocus: AudioFocus,
    private val hushOthers: () -> Unit,
    private val scope: CoroutineScope,
    private val engineScope: CoroutineScope,
) {
    private var shown = AlertSnapshot.NONE
    private var tries = 0
    private var lastSecondSaid: Int? = null

    @Volatile
    private var introduced = false

    private var speaking: Job? = null

    /** One phrase at a time. It guards all that follows. */
    private val turn = Mutex()
    private var lease: AudioFocusLease? = null
    private var engine: CrashVoiceEngine? = null

    /** The last phrase being told to stop. */
    private var cut: Job? = null

    /** Told to the page. While it has not answered it is not told again. */
    private var hush: Job? = null

    fun start() {
        scope.launch { alert.collect(::hear) }
    }

    private fun hear(next: AlertSnapshot) {
        val before = shown
        shown = next
        when (val state = next.state) {
            is CrashAlertState.Countdown -> count(next, state, isNew = next.runId != before.runId)
            // What was being said about cancelling is no longer true.
            CrashAlertState.SosSending -> replace { relax() }
            CrashAlertState.SosRetryPending -> sayLast(CrashPhrase.WillRetry)
            is CrashAlertState.SosSent -> sayLast(if (state.isSimulation) CrashPhrase.TestOver else CrashPhrase.Sent)
            CrashAlertState.SosFailed -> sayLast(CrashPhrase.NotSent)
            CrashAlertState.SosUnconfirmed -> sayLast(CrashPhrase.Unconfirmed)
            // After an outcome it is only the alert going away: the phrase that tells it may finish.
            CrashAlertState.Idle -> if (before.state.isCancellable) {
                sayLast(if (before.state.isSimulationState()) CrashPhrase.TestOver else CrashPhrase.Cancelled)
            }
        }
    }

    private fun count(now: AlertSnapshot, state: CrashAlertState.Countdown, isNew: Boolean) {
        if (isNew) {
            tries = 0
            introduced = false
            lastSecondSaid = null
        } else if (speaking?.isActive == true) {
            return
        }
        if (!introduced && tries < MAX_TRIES) {
            tries++
            replace {
                val isCounting = { alert.value.let { it.runId == now.runId && it.state is CrashAlertState.Countdown } }
                introduced = say(START_LIMIT_MILLIS, isCounting) { CrashPhrase.Started(handlebarHeard(), state.isSimulation) }
            }
        } else if (isWorthSaying(state.secondsRemaining)) {
            lastSecondSaid = state.secondsRemaining
            val isOnScreen = { alert.value == now }
            replace { say(SECOND_START_LIMIT_MILLIS, isOnScreen) { CrashPhrase.SecondsLeft(state.secondsRemaining) } }
        }
    }

    private fun isWorthSaying(seconds: Int): Boolean {
        val last = lastSecondSaid
        return seconds == 5 || if (last == null) seconds >= 9 else seconds == 10 && last >= 15
    }

    private fun sayLast(phrase: CrashPhrase) = replace {
        say(START_LIMIT_MILLIS) { phrase }
        relax()
    }

    /** Cuts what is being said and goes on with [next]. */
    private fun replace(next: suspend () -> Unit) {
        speaking?.cancel()
        speaking = scope.launch { turn.withLock { next() } }
    }

    /**
     * Whether the voice got to start. [isTrue] is asked until then, the last time by the engine as it
     * starts, and a phrase that is no longer true is not said. It never waits for an engine to come back.
     */
    private suspend fun say(startLimitMillis: Long, isTrue: () -> Boolean = { true }, phrase: () -> CrashPhrase): Boolean {
        val started = CompletableDeferred<Unit>()
        try {
            if (lease == null) lease = audioFocus.request(AudioFocusKind.TRANSIENT_MAY_DUCK)
            // The engine has one queue: what cuts the last phrase must not arrive in the middle of this one.
            if (withTimeoutOrNull(GRACE_MILLIS) { cut?.join() ?: Unit } == null) dropEngine()
            cut = null
            val text = words(phrase())
            val voice = utter(engine ?: newEngine().also { engine = it }, text, isTrue, started)
            try {
                follow(voice, started, startLimitMillis, isTrue)
            } finally {
                if (!voice.isCompleted) {
                    cut = engineScope.launch {
                        voice.cancel()
                        voice.join()
                    }
                }
            }
        } catch (failure: Exception) {
            if (failure.isCancellationOfTheCaller()) throw failure
            Log.w(failure, "The voice of the crash alert failed; the beeps go on")
        }
        return started.isCompleted
    }

    private fun utter(engine: CrashVoiceEngine, text: String, isTrue: () -> Boolean, started: CompletableDeferred<Unit>): Job {
        val hushed = hush?.takeIf { it.isActive } ?: onEngine { hushOthers() }.also { hush = it }
        return onEngine {
            withTimeoutOrNull(GRACE_MILLIS) { hushed.join() }
            val own = currentCoroutineContext().job
            if (isTrue()) engine.speak(text) { if (isTrue()) started.complete(Unit) else own.cancel() }
        }
    }

    /** Returns when the phrase is over, or when there is no reason to go on with it. */
    private suspend fun follow(voice: Job, started: CompletableDeferred<Unit>, startLimitMillis: Long, isTrue: () -> Boolean) {
        val answered = CompletableDeferred<Unit>()
        voice.invokeOnCompletion { answered.complete(Unit) }
        started.invokeOnCompletion { answered.complete(Unit) }
        var waited = 0L
        while (!answered.isCompleted && waited < startLimitMillis && isTrue()) {
            withTimeoutOrNull(CHECK_MILLIS) { answered.await() }
            waited += CHECK_MILLIS
        }
        if (started.isCompleted) withTimeoutOrNull(END_LIMIT_MILLIS) { voice.join() }
        if (!voice.isCompleted) Log.w("A phrase of the crash alert did not make it in time (started=%s)", started.isCompleted)
    }

    private fun relax() {
        try {
            lease?.abandon()
        } catch (failure: RuntimeException) {
            Log.w(failure, "The crash alert could not give the audio focus back")
        }
        lease = null
        dropEngine()
    }

    /** The next phrase gets a new one. This one may be hung, so nobody waits for it to close. */
    private fun dropEngine() {
        val old = engine ?: return
        engine = null
        onEngine { old.release() }
    }

    private fun onEngine(work: suspend () -> Unit): Job = engineScope.launch {
        try {
            work()
        } catch (failure: Exception) {
            if (failure.isCancellationOfTheCaller()) throw failure
            Log.w(failure, "The speech engine failed in a crash alert; the beeps go on")
        }
    }

    private companion object {
        const val MAX_TRIES = 4

        /** Covers an engine that has to be brought up first. */
        const val START_LIMIT_MILLIS = 5_000L
        const val SECOND_START_LIMIT_MILLIS = 600L
        const val END_LIMIT_MILLIS = 15_000L

        /** What an engine that works needs to stop. */
        const val GRACE_MILLIS = 300L
        const val CHECK_MILLIS = 50L
    }
}
