package com.opensab.cluster.safety

import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.logging.Log
import com.opensab.sab.session.InterruptionOutcome
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionParticipant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Watches the accelerometer while the bike is connected and crash detection is enabled with an
 * emergency contact phone.
 *
 * A session starts the watch, but does not own it: a crash is also what breaks the link, seconds
 * before the detector can confirm the impact. The watch therefore runs on [monitorScope], which
 * outlives the session, and a session that closes while an impact awaits confirmation leaves it
 * running until the detector decides, for at most [LINGER_MILLIS]. A session that opens meanwhile
 * adopts it instead of starting over. With nothing pending, closing stops the watch at once.
 *
 * The accelerometer does not wake the phone, so the processor is held awake for as long as the sensor
 * is listened to. That lock is taken in slices of [AWAKE_SLICE_MILLIS] and is apart from the one of an
 * impact and the one of the countdown. Neither it nor the [CrashWatchRecord] decides anything: with or
 * without them the watch starts, ends and answers the same.
 *
 * Each sample goes through the detector on the thread that delivers it. Nothing received waits in a
 * queue, so nothing can be thrown away with one when the session closes.
 *
 * Every access to [detector] and to the watch itself is under [lock], because the samples arrive on
 * the thread of the sensor and the session opens and closes on its own dispatcher. The lock order is this class
 * and then [CrashAlertController], never the reverse.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashDetectionParticipant(
    private val controller: CrashAlertController,
    private val settings: Flow<CrashAlertSettings>,
    private val accelerometerSource: AccelerometerSource,
    private val monitorScope: CoroutineScope,
    private val detector: CrashDetector = CrashDetector(),
    private val holdAwake: (timeoutMillis: Long) -> AutoCloseable? = { null },
    private val holdAwakeWhileWatching: (timeoutMillis: Long) -> AutoCloseable? = { null },
    private val clock: PhoneClock = PhoneClock(),
) : SessionParticipant {

    override val name: String = "crash-detection"

    private val _confirmingImpact = MutableStateFlow(false)

    /**
     * Whether an impact is waiting for the detector's verdict. When the verdict is a crash, the
     * controller is already counting down by the time this turns false.
     */
    val confirmingImpact: StateFlow<Boolean> = _confirmingImpact.asStateFlow()

    /** One stretch of listening to the sensor, with its wake lock. */
    private class Stretch(val record: CrashWatchRecord, val awake: RenewedWakeLock)

    private val lock = Any()
    private var stretch: Stretch? = null

    /** Only to tell whether the wake lock is still worth renewing. */
    private var session: SabSession? = null
    private var watchId = 0L
    private var watchJob: Job? = null
    private var lingerJob: Job? = null
    private var sessionLive = false

    /** The link was lost and may come back: the watch goes on as if the session were there. */
    private var recovering = false
    private val unwatchedLocked: Boolean get() = !sessionLive && !recovering
    private var vehicleName: String? = null
    private var awaitingRearm = false
    private var wakeLease: AutoCloseable? = null

    /** Read by each sample, so a new value applies at once and does not restart the watch. */
    @Volatile
    private var sensitivity = CrashSensitivity.NORMAL

    override fun onSessionStarted(session: SabSession) {
        synchronized(lock) {
            sessionLive = true
            recovering = false
            this.session = session
            vehicleName = session.connected?.vehicle?.displayName
            if (_confirmingImpact.value) {
                Log.w("Link is back while an impact awaits confirmation: keeping it")
                lingerJob?.cancel()
                lingerJob = null
                stretch?.awake?.renew()
            } else if (!session.isRecovery || watchJob == null) {
                stopWatchLocked()
                startWatchLocked()
            }
        }
    }

    override fun onSessionClosing(session: SabSession) {
        controller.alert.value.runId?.let { controller.cancelIfCurrent(it, simulationOnly = true, playCue = false) }
        synchronized(lock) {
            sessionLive = false
            this.session = null
            recovering = session.recoveryExpected
            if (!recovering) endWatchLocked()
        }
    }

    /** A crash is a likely reason for the link to drop, so only the end of the recovery ends the watch. */
    override fun onInterruption(outcome: InterruptionOutcome) {
        if (outcome != InterruptionOutcome.ENDED) return
        synchronized(lock) {
            if (!recovering) return
            recovering = false
            endWatchLocked()
        }
    }

    private fun endWatchLocked() {
        if (!_confirmingImpact.value) return stopWatchLocked()
        Log.w("Session closing while an impact awaits confirmation: still watching")
        val id = watchId
        lingerJob = monitorScope.launch {
            delay(LINGER_MILLIS)
            synchronized(lock) { if (watchId == id && unwatchedLocked) stopWatchLocked() }
        }
    }

    private fun startWatchLocked() {
        val id = watchId
        watchJob = monitorScope.launch {
            try {
                // Only turning detection on or off restarts it. The rider may change anything else
                // while an impact awaits confirmation.
                settings
                    .onEach {
                        sensitivity = it.sensitivity
                        synchronized(lock) { stretch?.record?.checkRange(sensitivity) }
                    }
                    .map { it.enabled && it.dialablePhone() != null }
                    .distinctUntilChanged()
                    .collectLatest { watching ->
                        if (!restartDetector(id) || !watching) return@collectLatest
                        keepingAwake(id) {
                            withContext(Dispatchers.Unconfined) {
                                accelerometerSource.samples().collect { onSample(id, it) }
                            }
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(failure, "Crash detection stopped: the accelerometer watch failed")
                synchronized(lock) { if (watchId == id) stopWatchLocked() }
            }
        }
    }

    private suspend fun keepingAwake(id: Long, listen: suspend () -> Unit) {
        val current = synchronized(lock) { if (watchId == id) startStretchLocked() else return }
        try {
            coroutineScope {
                val renewal = launch {
                    while (true) {
                        delay(AWAKE_RENEWAL_MILLIS)
                        renew(current)
                    }
                }
                listen()
                renewal.cancel()
            }
        } finally {
            synchronized(lock) { if (stretch === current) endStretchLocked() }
        }
    }

    private fun startStretchLocked(): Stretch {
        val sensor = try {
            accelerometerSource.describe()
        } catch (failure: Exception) {
            Log.w(failure, "Could not read what the accelerometer measures")
            null
        }
        val awake = RenewedWakeLock(AWAKE_SLICE_MILLIS, clock.elapsedMillis, holdAwakeWhileWatching)
        val started = Stretch(CrashWatchRecord(clock, sensor), awake)
        stretch = started
        started.record.started(sensitivity, heldAwake = awake.renew())
        return started
    }

    private fun endStretchLocked() {
        val ended = stretch ?: return
        stretch = null
        ended.awake.release()
        ended.record.ended(ended.awake.heldMillis())
    }

    /**
     * Touches the wake lock and nothing else. A session is already closed while its other participants
     * close, so finding it closed is no reason to stop watching: the lock just runs out if nobody comes.
     */
    private fun renew(current: Stretch) = synchronized(lock) {
        val watched = session
        when {
            stretch !== current -> Unit
            recovering -> current.awake.renew()
            watched == null -> Unit
            watched.isClosed && !watched.recoveryExpected -> {
                Log.w("Not renewing the wake lock of crash detection: the session is closed")
                session = null
            }
            else -> current.awake.renew()
        }
    }

    private fun stopWatchLocked() {
        ++watchId
        endStretchLocked()
        watchJob?.cancel()
        watchJob = null
        lingerJob?.cancel()
        lingerJob = null
        awaitingRearm = false
        detector.reset()
        publishVerdictLocked()
    }

    /** False when a newer watch replaced [id]. */
    private fun restartDetector(id: Long): Boolean = synchronized(lock) {
        if (watchId != id) return false
        awaitingRearm = false
        detector.reset()
        publishVerdictLocked()
        if (unwatchedLocked) stopWatchLocked()
        watchId == id
    }

    private fun onSample(id: Long, sample: AccelSample) {
        synchronized(lock) {
            if (watchId != id) return
            stretch?.record?.sample(sample.timestampMillis)
            if (awaitingRearm && !controller.state.value.isRealAlertActive()) {
                detector.reset()
                awaitingRearm = false
            }
            if (detector.onSample(sample, sensitivity) != null) {
                awaitingRearm = true
                controller.startCountdown(vehicleName = vehicleName)
                keepAwakeUntilTheCountdownHoldsItsOwnLock()
            }
            publishVerdictLocked()
            if (unwatchedLocked && !detector.isConfirmingImpact) stopWatchLocked()
        }
    }

    private fun publishVerdictLocked() {
        val confirming = detector.isConfirmingImpact
        if (confirming == _confirmingImpact.value) return
        if (confirming) {
            wakeLease = holdAwakeBestEffort()
        } else {
            wakeLease?.let(::release)
            wakeLease = null
        }
        _confirmingImpact.value = confirming
    }

    /** The countdown takes its lock from its own coroutine; releasing before that could sleep the CPU. */
    private fun keepAwakeUntilTheCountdownHoldsItsOwnLock() {
        val lease = wakeLease ?: return
        wakeLease = null
        monitorScope.launch {
            try {
                delay(WAKE_HANDOVER_MILLIS)
            } finally {
                release(lease)
            }
        }
    }

    private fun holdAwakeBestEffort(): AutoCloseable? = try {
        holdAwake(LINGER_MILLIS + WAKE_HANDOVER_MILLIS)
    } catch (failure: Exception) {
        Log.w(failure, "Wake lock failed while confirming an impact; carrying on without it")
        null
    }

    private fun release(lease: AutoCloseable) {
        try {
            lease.close()
        } catch (failure: Exception) {
            Log.w(failure, "Could not release the impact wake lock")
        }
    }

    companion object {
        /** The detector's whole window plus a margin for late samples. */
        const val LINGER_MILLIS = CrashDetector.DEFAULT_STILLNESS_WINDOW_MILLIS + 3_000L

        /** How long the processor may stay awake if nothing renews or releases it. */
        const val AWAKE_SLICE_MILLIS = 5 * 60_000L
        const val AWAKE_RENEWAL_MILLIS = 2 * 60_000L
        private const val WAKE_HANDOVER_MILLIS = 1_000L
    }
}
