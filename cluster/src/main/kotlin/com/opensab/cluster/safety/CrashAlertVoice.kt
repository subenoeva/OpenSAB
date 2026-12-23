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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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

/**
 * Says a crash alert aloud, over its beeps. It is there however quiet the guided voice is set, during a
 * call too: a rider who does not know that an SOS is about to go cannot stop it, and what the other
 * side of the call may hear does no harm.
 *
 * **It only watches.** The countdown, the SMS and the cancellation do not know that it exists, so
 * nothing here can delay or stop them: an engine that fails, is missing or never answers leaves the
 * beeps as they were.
 *
 * **A second is said while it is the one on screen**, or not at all: the voice has [SECOND_START_LIMIT_MILLIS]
 * to start. There are three at most, clear of the last three beeps: one after the first phrase, ten and five.
 *
 * [hushOthers] cuts what a page is saying, and [rest] lets the engine go when there is nothing left to say.
 */
class CrashAlertVoice(
    private val alert: StateFlow<AlertSnapshot>,
    private val handlebarHeard: () -> Boolean,
    private val words: (CrashPhrase) -> String,
    private val synthesizer: SpeechSynthesizer,
    private val audioFocus: AudioFocus,
    private val hushOthers: () -> Unit,
    private val rest: () -> Unit,
    private val scope: CoroutineScope,
) {
    private var shown = AlertSnapshot.NONE
    private var tries = 0
    private var lastSecondSaid: Int? = null

    @Volatile
    private var introduced = false

    /** The phrase being said. Each waits for the one before, so only one at a time touches [lease]. */
    private var speaking: Job? = null
    private var lease: AudioFocusLease? = null

    fun start() {
        scope.launch { alert.collect(::follow) }
    }

    private fun follow(next: AlertSnapshot) {
        val before = shown
        shown = next
        when (val state = next.state) {
            is CrashAlertState.Countdown -> count(state, isNew = next.runId != before.runId)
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

    private fun count(state: CrashAlertState.Countdown, isNew: Boolean) {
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
                introduced = say(START_LIMIT_MILLIS) { CrashPhrase.Started(handlebarHeard(), state.isSimulation) }
            }
        } else if (isWorthSaying(state.secondsRemaining)) {
            lastSecondSaid = state.secondsRemaining
            replace { say(SECOND_START_LIMIT_MILLIS) { CrashPhrase.SecondsLeft(state.secondsRemaining) } }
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
        val previous = speaking
        previous?.cancel()
        speaking = scope.launch {
            previous?.join()
            next()
        }
    }

    /** Whether the voice got to start. */
    private suspend fun say(startLimitMillis: Long, phrase: () -> CrashPhrase): Boolean {
        val started = CompletableDeferred<Unit>()
        try {
            if (lease == null) lease = audioFocus.request(AudioFocusKind.TRANSIENT_MAY_DUCK)
            hushOthers()
            val text = words(phrase())
            coroutineScope {
                val voice = launch { synthesizer.speak(text) { started.complete(Unit) } }
                val limit = launch {
                    if (withTimeoutOrNull(startLimitMillis) { started.await() } != null) delay(END_LIMIT_MILLIS)
                    Log.w("The voice of the crash alert did not answer in time (started=%s)", started.isCompleted)
                    voice.cancel()
                }
                voice.join()
                limit.cancel()
            }
        } catch (failure: Exception) {
            if (failure.isCancellationOfTheCaller()) throw failure
            Log.w(failure, "The voice of the crash alert failed; the beeps go on")
        }
        return started.isCompleted
    }

    private fun relax() {
        try {
            lease?.abandon()
            lease = null
            rest()
        } catch (failure: RuntimeException) {
            Log.w(failure, "The voice of the crash alert could not be put to rest")
        }
    }

    private companion object {
        const val MAX_TRIES = 4

        /** Covers an engine that has to be brought up first. */
        const val START_LIMIT_MILLIS = 5_000L
        const val SECOND_START_LIMIT_MILLIS = 600L
        const val END_LIMIT_MILLIS = 15_000L
    }
}
