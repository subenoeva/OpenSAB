package com.opensab.cluster.safety

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.EmergencySmsFormatter
import com.opensab.logging.Log
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Live state of an active crash alert countdown or SOS dispatch. */
sealed interface CrashAlertState {
    data object Idle : CrashAlertState
    data class Countdown(val secondsRemaining: Int, val isSimulation: Boolean = false) : CrashAlertState
    data object SosSending : CrashAlertState
    data class SosSent(val isSimulation: Boolean = false) : CrashAlertState
    data object SosFailed : CrashAlertState

    /** The SMS did not leave and another attempt is on its way. It can still be cancelled. */
    data object SosRetryPending : CrashAlertState

    /** Nobody can say whether the SMS left, so it is not sent again. */
    data object SosUnconfirmed : CrashAlertState

    /** Whether [CrashAlertController.cancel] can still prevent an SMS, or a test from going on. */
    val isCancellable: Boolean get() = this is Countdown || this is SosRetryPending

    /** Whether it only says how the alert ended: nothing left to cancel, and nothing on its way. */
    val isOutcome: Boolean get() = this is SosSent || this is SosFailed || this is SosUnconfirmed

    fun isSimulationState(): Boolean = when (this) {
        is Countdown -> isSimulation
        is SosSent -> isSimulation
        Idle, SosSending, SosFailed, SosRetryPending, SosUnconfirmed -> false
    }

    fun isRealAlertActive(): Boolean = when (this) {
        is Countdown -> !isSimulation
        is SosSent -> !isSimulation
        SosSending, SosFailed, SosRetryPending, SosUnconfirmed -> true
        Idle -> false
    }
}

/**
 * Single owner of the crash-alert countdown and emergency SMS dispatch.
 *
 * A real alert runs on [alertScope], which outlives the Bluetooth session: losing the motorcycle is
 * what a crash looks like, and neither a lost link nor a requested disconnect may silence an alert
 * that already started. Only [cancelIfCurrent] and [takePress] stop one, and both need to know which
 * one. A simulation may run on the scope of the screen that asked for it.
 *
 * Any handlebar press stops it immediately via [takePress]. A Cancel on the phone goes through
 * [cancelIfCurrent], which only reaches the alert it was drawn for. If the countdown reaches zero
 * without cancellation, dispatches the SOS SMS (unless it is a simulation).
 *
 * All transitions of [countdownJob], [startedAt], [lastRealSos], [_alert] and [_state] are
 * serialized under [lock] because UI simulations run on the main thread while monitoring runs on
 * [alertScope].
 *
 * Each real countdown job owns its own bounded wake lease through SMS dispatch.
 *
 * [CrashAlertController] owns both acceptance of a cancellation and the SMS commitment decision.
 * The sender requests commitment immediately before dispatch. Under [lock] the current run
 * commits the cooldown and enters [CrashAlertState.SosSending], which a rider press cannot cancel.
 *
 * **Retries:** an SMS that definitely did not leave is tried again after each of
 * [SOS_RETRY_WAITS_MILLIS], as the same run and still cancellable between attempts. One whose result
 * is uncertain is not: the contact may have it already, and the alert ends as
 * [CrashAlertState.SosUnconfirmed]. A fall can only be announced twice if the phone reports as failed
 * a message that the network did take.
 *
 * **Post-SOS cooldown:** once a real SOS SMS is committed, further real countdowns are ignored
 * for [postSosCooldownMillis], measured with [clockMillis], a monotonic clock that includes
 * deep sleep. This prevents repeated impacts from flooding the emergency contact. Simulations
 * bypass the cooldown. The controller retains it across Bluetooth reconnects, and clears it only
 * when the sender reports a definitive rejection of that commitment.
 */
class CrashAlertController(
    private val alertScope: CoroutineScope,
    private val smsSender: SmsSender,
    private val cuePlayer: CuePlayer,
    private val currentSettings: () -> CrashAlertSettings,
    private val clockMillis: () -> Long,
    private val lastKnownPosition: suspend () -> Pair<Double, Double>? = { null },
    private val resultDisplayMillis: Long = DEFAULT_RESULT_DISPLAY_MILLIS,
    private val postSosCooldownMillis: Long = DEFAULT_POST_SOS_COOLDOWN_MILLIS,
    private val holdAwake: (timeoutMillis: Long) -> AutoCloseable? = { null },
) {
    private data class SosCommit(val runId: AlertRunId, val atMillis: Long)

    private val _alert = MutableStateFlow(AlertSnapshot.NONE)

    /** The state together with the run it belongs to. What a surface with a Cancel has to observe. */
    val alert: StateFlow<AlertSnapshot> = _alert.asStateFlow()

    private val _state = MutableStateFlow<CrashAlertState>(CrashAlertState.Idle)

    /** [alert] without its identity, for whoever only shows or waits. */
    val state: StateFlow<CrashAlertState> = _state.asStateFlow()

    private val lock = Any()

    /** When the current alert started, on the clock of [HandlebarEvent.ButtonPressed.pressedAt]. */
    private var startedAt: Long = 0L
    private var countdownJob: Job? = null
    private var lastRealSos: SosCommit? = null

    /**
     * [overrideScope] applies to simulations only. [vehicleName] is taken now and not when the SMS
     * leaves, because by then the session that knows it may be gone.
     */
    fun startCountdown(
        isSimulation: Boolean = false,
        overrideScope: CoroutineScope? = null,
        vehicleName: String? = null,
    ) {
        val settings = currentSettings()
        val totalSeconds = settings.normalizedCountdownSeconds()

        var jobToCancel: Job? = null
        var jobToStart: Job? = null
        synchronized(lock) {
            val targetScope = if (isSimulation) overrideScope ?: alertScope else alertScope
            if (!targetScope.isActive) return
            val currentState = _alert.value.state
            val canStart = currentState is CrashAlertState.Idle ||
                (!isSimulation && currentState.isSimulationState())
            if (!canStart) return
            if (!isSimulation && isInPostSosCooldownLocked()) {
                Log.w("Ignoring crash alert: a real SOS was committed less than %dms ago", postSosCooldownMillis)
                return
            }

            val deadlineMillis = clockMillis() + totalSeconds * 1_000L
            val runId = AlertRunId(UUID.randomUUID().toString())
            startedAt = System.nanoTime()
            jobToCancel = countdownJob
            val job = targetScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val wakeLease = if (isSimulation) null else holdAwakeBestEffort(
                        (deadlineMillis - clockMillis()).coerceAtLeast(0L) + SOS_DISPATCH_WAKE_BUDGET_MILLIS
                    )
                    wakeLease.use {
                        var lastTick: Int? = null
                        while (true) {
                            val remainingMillis = deadlineMillis - clockMillis()
                            if (remainingMillis <= 0L) break
                            val secondsRemaining = ((remainingMillis + 999L) / 1_000L).toInt()
                            if (secondsRemaining != lastTick) {
                                if (!updateStateIfCurrent(
                                        runId, CrashAlertState.Countdown(secondsRemaining, isSimulation)
                                    )
                                ) return@launch
                                if (lastTick == null || secondsRemaining % 5 == 0 || secondsRemaining <= 3) {
                                    sound(Cue.FAILURE)
                                }
                                lastTick = secondsRemaining
                            }
                            val nextTickAt = deadlineMillis - (secondsRemaining - 1) * 1_000L
                            delay(nextTickAt - clockMillis())
                        }
                        ensureActive()

                        if (isSimulation) {
                            Log.i("Simulated crash countdown finished (no SMS sent)")
                            if (!updateStateIfCurrent(runId, CrashAlertState.SosSent(isSimulation = true))) {
                                return@launch
                            }
                            sound(Cue.SUCCESS)
                        } else {
                            val phone = settings.dialablePhone()
                            val outcome = if (phone == null) {
                                Log.w("Crash countdown expired with no emergency phone to dial")
                                CrashAlertState.SosFailed
                            } else {
                                sendUntilSettled(runId, phone, vehicleName) ?: return@launch
                            }
                            if (!updateStateIfCurrent(runId, outcome)) return@launch
                            Log.w("Emergency SOS finished: %s", outcome)
                            sound(if (outcome is CrashAlertState.SosSent) Cue.SUCCESS else Cue.FAILURE)
                        }
                    }

                    delay(resultDisplayMillis)
                } finally {
                    resetIfCurrent(runId)
                }
            }
            // Published once its job is in place, because an observer may cancel it from inside the emission.
            countdownJob = job
            publishLocked(runId, CrashAlertState.Countdown(totalSeconds, isSimulation = isSimulation))
            job.invokeOnCompletion { resetIfCurrent(runId) }
            jobToStart = job
        }
        jobToCancel?.cancel()
        val started = jobToStart
        if (started != null) {
            Log.w("Starting crash alert countdown (%ds, simulation=%s)", totalSeconds, isSimulation)
            started.start()
        }
    }

    /**
     * Cancels the alert [runId] was shown for, and only that one: false when it already ended, was
     * replaced by another, or has nothing left to prevent because its SMS was committed or it only
     * shows an outcome. The check and the cancellation are one step under the same [lock] as the
     * commitment, so true means that no SMS will leave.
     *
     * This is the way in for anything drawn on a screen, whose press can arrive late. With
     * [simulationOnly] a real alert is refused even if the identity matches.
     */
    fun cancelIfCurrent(runId: AlertRunId, simulationOnly: Boolean = false, playCue: Boolean = true): Boolean =
        cancelWhen(playCue) { shown ->
            shown.runId == runId && shown.state.isCancellable &&
                (!simulationOnly || shown.state.isSimulationState())
        }

    /**
     * Puts away the outcome of [runId], and only that one. It never cancels: false while there is
     * still something to cancel or an SMS on its way, so a Dismiss that arrives late or was drawn for
     * another alert does nothing.
     */
    fun dismissIfCurrent(runId: AlertRunId): Boolean =
        cancelWhen(playCue = false) { shown -> shown.runId == runId && shown.state.isOutcome }

    /**
     * Any handlebar press cancels the alert there was when it was made, and no other: one made before
     * the current alert started is not taken, however late it gets here. It also dismisses an outcome.
     * False when nothing was cancelled, and then the press is free for whoever else wants it.
     */
    fun takePress(press: HandlebarEvent.ButtonPressed): Boolean =
        cancelWhen(playCue = true) { shown ->
            shown.state !is CrashAlertState.Idle && shown.state !is CrashAlertState.SosSending &&
                press.pressedAt >= startedAt
        }

    private inline fun cancelWhen(playCue: Boolean, accepts: (AlertSnapshot) -> Boolean): Boolean {
        val (jobToCancel, preventedSos) = synchronized(lock) {
            val current = _alert.value
            if (!accepts(current)) return false
            val job = countdownJob
            countdownJob = null
            publishLocked(null, CrashAlertState.Idle)
            job to current.state.isCancellable
        }
        jobToCancel?.cancel()
        if (preventedSos) {
            Log.i("Crash alert cancelled by rider")
            if (playCue) sound(Cue.LEAVE)
        }
        return true
    }

    /**
     * The one writer of both flows. An observer that runs inside the first emission may publish again
     * before the second, so [_state] takes what [_alert] holds by then and not what this call brought.
     */
    private fun publishLocked(runId: AlertRunId?, next: CrashAlertState) {
        _alert.value = AlertSnapshot(runId, next)
        _state.value = _alert.value.state
    }

    private fun isCurrentLocked(runId: AlertRunId): Boolean = _alert.value.runId == runId

    /**
     * Sends the SOS, and sends it again only while every attempt definitely failed. Returns the final
     * state, or null when the run was cancelled meanwhile.
     *
     * The CPU is held awake for the whole wait: `delay` does not count deep sleep, and a phone lying
     * next to a crash has nothing else to wake it up.
     */
    private suspend fun sendUntilSettled(runId: AlertRunId, phone: String, vehicleName: String?): CrashAlertState? {
        attempt(runId, phone, vehicleName)?.let { return it }
        val giveUpAt = clockMillis() + SOS_RETRY_WINDOW_MILLIS
        return holdAwakeBestEffort(SOS_RETRY_WINDOW_MILLIS + SOS_DISPATCH_WAKE_BUDGET_MILLIS).use {
            for (wait in SOS_RETRY_WAITS_MILLIS) {
                if (!updateStateIfCurrent(runId, CrashAlertState.SosRetryPending)) return@use null
                Log.w("Emergency SOS SMS failed; trying again in %d ms", wait)
                sound(Cue.FAILURE)
                delay(wait)
                if (clockMillis() >= giveUpAt) break
                attempt(runId, phone, vehicleName)?.let { return@use it }
            }
            CrashAlertState.SosFailed
        }
    }

    /** One send with a fresh position. Null when nothing left the phone, so it is safe to repeat. */
    private suspend fun attempt(runId: AlertRunId, phone: String, vehicleName: String?): CrashAlertState? {
        val pos = resolvePositionBestEffort()
        val sms = EmergencySmsFormatter.format(
            latitude = pos?.first,
            longitude = pos?.second,
            vehicleName = vehicleName,
        )
        return when (dispatch(runId, phone, sms)) {
            SmsSendResult.SENT -> CrashAlertState.SosSent()
            SmsSendResult.UNCERTAIN -> CrashAlertState.SosUnconfirmed
            SmsSendResult.FAILED -> null
        }
    }

    /**
     * [alertScope] has no parent to report to, so a sender that throws is a result and not a crash.
     * After the commitment nobody knows how far it got.
     */
    private suspend fun dispatch(runId: AlertRunId, phone: String, sms: String): SmsSendResult = try {
        smsSender.send(
            phone,
            sms,
            tryCommit = { tryCommitSos(runId) },
            onDispatchRejected = { rollbackSosCommit(runId) },
        )
    } catch (failure: Exception) {
        if (failure.isCancellationOfTheCaller()) throw failure
        Log.e(failure, "Emergency SOS SMS sender failed")
        if (isCommitted(runId)) SmsSendResult.UNCERTAIN else SmsSendResult.FAILED
    }

    /** A tone that fails must never take the countdown with it. */
    private fun sound(cue: Cue) {
        try {
            cuePlayer.play(cue)
        } catch (failure: RuntimeException) {
            Log.w(failure, "Could not play the %s cue of the crash alert", cue)
        }
    }

    private fun tryCommitSos(runId: AlertRunId): Boolean = synchronized(lock) {
        if (!isCurrentLocked(runId) || !_alert.value.state.isCancellable) return false
        lastRealSos = SosCommit(runId, clockMillis())
        publishLocked(runId, CrashAlertState.SosSending)
        true
    }

    /** Whether the attempt in progress was committed and not rejected since. */
    private fun isCommitted(runId: AlertRunId): Boolean = synchronized(lock) {
        _alert.value.state is CrashAlertState.SosSending && lastRealSos?.runId == runId
    }

    private fun rollbackSosCommit(runId: AlertRunId) {
        synchronized(lock) {
            if (lastRealSos?.runId == runId) lastRealSos = null
        }
    }

    private fun isInPostSosCooldownLocked(): Boolean {
        val sentAt = lastRealSos?.atMillis ?: return false
        return clockMillis() - sentAt < postSosCooldownMillis
    }

    /** Whether the run goes on: it may have been over before, or have ended as this was published. */
    private fun updateStateIfCurrent(runId: AlertRunId, next: CrashAlertState): Boolean = synchronized(lock) {
        if (!isCurrentLocked(runId)) return false
        publishLocked(runId, next)
        isCurrentLocked(runId)
    }

    private fun resetIfCurrent(runId: AlertRunId) {
        synchronized(lock) {
            if (isCurrentLocked(runId)) {
                countdownJob = null
                publishLocked(null, CrashAlertState.Idle)
            }
        }
    }

    private fun holdAwakeBestEffort(timeoutMillis: Long): AutoCloseable? = try {
        holdAwake(timeoutMillis)
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Log.w(e, "Crash SOS wake lock failed; continuing the countdown without it")
        null
    }

    private suspend fun resolvePositionBestEffort(): Pair<Double, Double>? = try {
        withTimeoutOrNull(LOCATION_LOOKUP_TIMEOUT_MILLIS) {
            lastKnownPosition()
        }
    } catch (e: Exception) {
        if (e.isCancellationOfTheCaller()) throw e
        Log.w(e, "Crash SOS location lookup failed; dispatching without coordinates")
        null
    }

    companion object {
        // Covers the 3 s position lookup, the wait for the SMS result and dispatch overhead.
        private const val SOS_DISPATCH_WAKE_BUDGET_MILLIS = SmsSender.GUARDED_RESULT_TIMEOUT_MILLIS + 5_000L
        const val DEFAULT_RESULT_DISPLAY_MILLIS = 5_000L
        const val LOCATION_LOOKUP_TIMEOUT_MILLIS = 3_000L
        const val DEFAULT_POST_SOS_COOLDOWN_MILLIS = 60_000L

        /** No attempt starts later than this after the first failure, however long each one took. */
        const val SOS_RETRY_WINDOW_MILLIS = 15 * 60_000L

        /** The wait before each retry: close together at first, and just under twelve minutes in all. */
        val SOS_RETRY_WAITS_MILLIS = listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 240_000L)
    }
}
