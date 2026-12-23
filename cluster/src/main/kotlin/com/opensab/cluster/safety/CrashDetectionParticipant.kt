package com.opensab.cluster.safety

import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.logging.Log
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
 * adopts it instead of starting over.
 *
 * With nothing pending, the impact may still be among samples that have not arrived. The watch goes on
 * until the first one taken after the session closed, or [LATE_SAMPLES_MILLIS] if none comes. Only an
 * impact from before the close counts, so putting the phone away after the ride is never one.
 *
 * The accelerometer does not wake the phone, so the processor is held awake while there is something
 * to watch for: a connected session with detection on, or the wait after it. That lock is taken in
 * slices of [AWAKE_SLICE_MILLIS] and is apart from the one of an impact and the one of the countdown.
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
    private val clock: PhoneClock,
    private val detector: CrashDetector = CrashDetector(),
    private val holdAwake: (timeoutMillis: Long) -> AutoCloseable? = { null },
    private val holdAwakeWhileWatching: (timeoutMillis: Long) -> AutoCloseable? = { null },
) : SessionParticipant {

    override val name: String = "crash-detection"

    private val _confirmingImpact = MutableStateFlow(false)

    /**
     * Whether an impact is waiting for the detector's verdict. When the verdict is a crash, the
     * controller is already counting down by the time this turns false.
     */
    val confirmingImpact: StateFlow<Boolean> = _confirmingImpact.asStateFlow()

    private val _catchingUp = MutableStateFlow(false)

    /** Whether the session is gone and its last samples may still arrive. */
    val catchingUp: StateFlow<Boolean> = _catchingUp.asStateFlow()

    /** One stretch of listening to the sensor, with its wake lock. */
    private class Stretch(val record: CrashWatchRecord, val awake: RenewedWakeLock)

    private val lock = Any()
    private var watchId = 0L
    private var watchJob: Job? = null
    private var lingerJob: Job? = null
    private var session: SabSession? = null
    private val sessionLive: Boolean get() = session != null
    private var stretch: Stretch? = null

    /** When the session closed, on the clock of the sensor. */
    private var closedAt = Long.MAX_VALUE
    private var vehicleName: String? = null
    private var awaitingRearm = false
    private var wakeLease: AutoCloseable? = null

    /** Read by each sample, so a new value applies at once and does not restart the watch. */
    @Volatile
    private var sensitivity = CrashSensitivity.NORMAL

    override fun onSessionStarted(session: SabSession) {
        synchronized(lock) {
            this.session = session
            vehicleName = session.connected?.vehicle?.displayName
            if (_confirmingImpact.value || _catchingUp.value) {
                if (_confirmingImpact.value) Log.w("Link is back while an impact awaits confirmation: keeping it")
                lingerJob?.cancel()
                lingerJob = null
                publishVerdictLocked()
            } else {
                stopWatchLocked()
                startWatchLocked()
            }
        }
    }

    override fun onSessionClosing(session: SabSession) {
        controller.alert.value.runId?.let { controller.cancelIfCurrent(it, simulationOnly = true, playCue = false) }
        synchronized(lock) {
            this.session = null
            closedAt = stretch?.record?.sensorNow() ?: Long.MIN_VALUE
            if (_confirmingImpact.value) {
                Log.w("Session closing while an impact awaits confirmation: still watching")
                lingerLocked(LINGER_MILLIS)
            } else if (stretch == null || controller.state.value.isRealAlertActive()) {
                stopWatchLocked()
            } else {
                lingerLocked(LATE_SAMPLES_MILLIS)
                publishVerdictLocked()
            }
        }
    }

    private fun lingerLocked(millis: Long) {
        val id = watchId
        lingerJob?.cancel()
        lingerJob = monitorScope.launch {
            delay(millis)
            synchronized(lock) { if (watchId == id && !sessionLive) stopWatchLocked() }
        }
    }

    private fun startWatchLocked() {
        val id = watchId
        watchJob = monitorScope.launch {
            try {
                // Only turning detection on or off restarts it. The rider may change anything else
                // while an impact awaits confirmation.
                settings
                    .onEach(::applySensitivity)
                    .map { it.enabled && it.dialablePhone() != null }
                    .distinctUntilChanged()
                    .collectLatest { watching ->
                        if (!restartDetector(id) || !watching) return@collectLatest
                        listen(id)
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(failure, "Crash detection stopped: the accelerometer watch failed")
                synchronized(lock) { if (watchId == id) stopWatchLocked() }
            }
        }
    }

    private suspend fun listen(id: Long) {
        val current = synchronized(lock) { if (watchId == id) startStretchLocked() else return }
        try {
            coroutineScope {
                val renewal = launch {
                    while (true) {
                        delay(AWAKE_RENEWAL_MILLIS)
                        renew(id, current)
                    }
                }
                withContext(Dispatchers.Unconfined) {
                    accelerometerSource.samples().collect { onSample(id, it) }
                }
                renewal.cancel()
            }
        } finally {
            synchronized(lock) { if (stretch === current) endStretchLocked() }
        }
    }

    private fun startStretchLocked(): Stretch {
        val awake = RenewedWakeLock(AWAKE_SLICE_MILLIS, clock.elapsedMillis, holdAwakeWhileWatching)
        val started = Stretch(CrashWatchRecord(clock, accelerometerSource.describe()), awake)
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

    /** A session that ended without saying so must not keep the phone awake. */
    private fun renew(id: Long, current: Stretch) = synchronized(lock) {
        if (watchId != id || stretch !== current) return@synchronized
        if (session?.isClosed == true) {
            Log.w("The session was over and crash detection was still on: stopping it")
            session = null
            stopWatchLocked()
        } else {
            current.awake.renew()
        }
    }

    private fun applySensitivity(settings: CrashAlertSettings) {
        if (settings.sensitivity == sensitivity) return
        sensitivity = settings.sensitivity
        synchronized(lock) { stretch?.record?.checkRange(sensitivity) }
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
        if (!sessionLive) stopWatchLocked()
        watchId == id
    }

    private fun onSample(id: Long, sample: AccelSample) {
        synchronized(lock) {
            if (watchId != id) return
            stretch?.record?.sample(sample.timestampMillis)
            val wasConfirming = detector.isConfirmingImpact
            if (!sessionLive && !wasConfirming && sample.timestampMillis > closedAt) {
                stopWatchLocked()
                return
            }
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
            if (sessionLive) return
            if (!detector.isConfirmingImpact) {
                if (awaitingRearm || sample.timestampMillis > closedAt) stopWatchLocked()
            } else if (!wasConfirming) {
                Log.w("An impact from before the session closed arrived late: still watching")
                lingerLocked(LINGER_MILLIS)
            }
        }
    }

    /** There is always one of the two flows true between a session that closed and its verdict. */
    private fun publishVerdictLocked() {
        val confirming = detector.isConfirmingImpact
        val waiting = !sessionLive && stretch != null && !confirming
        if (waiting) _catchingUp.value = true
        publishConfirmingLocked(confirming)
        if (!waiting) _catchingUp.value = false
    }

    private fun publishConfirmingLocked(confirming: Boolean) {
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

        /** With the processor awake the last samples take milliseconds; this is for a sensor that gives no more. */
        const val LATE_SAMPLES_MILLIS = 3_000L

        /** How long the processor may stay awake if nothing renews or releases it. */
        const val AWAKE_SLICE_MILLIS = 5 * 60_000L
        const val AWAKE_RENEWAL_MILLIS = 2 * 60_000L
        private const val WAKE_HANDOVER_MILLIS = 1_000L
    }
}
