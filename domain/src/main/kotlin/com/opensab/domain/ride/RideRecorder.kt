package com.opensab.domain.ride

import com.opensab.domain.ride.metrics.Distance
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WmoCaption
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * **Owner of the recording in progress**: the receiver subscription, the filter, the motion state,
 * the batch not yet handed over and [live]. At most one recording at a time; it runs on the scope
 * [start] is given, the session's, and dies with it. The session outlives the ride: with the ride
 * over ([halted]), [startNew] opens another without the motorcycle having gone.
 *
 * It never writes a file: batches go to [sink] every [BATCH_MILLIS] or [BATCH_FIXES] fixes, and
 * [stop] hands over what is pending and the close without suspending, because a session's closing
 * participants may not launch. The store closes the segment on its own scope.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RideRecorder(
    private val sink: RideCommandSink,
    private val positions: RidePositionSource,
    private val pressure: PressureSource,
    private val conditions: DeviceConditions,
    private val signals: RideSignals,
    private val settings: Flow<RideSettings>,
    private val clock: () -> Long,
    private val newId: () -> String,
) : RideController {

    private data class Motion(val state: MotionState, val longStop: Boolean)

    /**
     * Whether fixes are being taken, and since which turn. [epoch] grows on every pause and resume:
     * with the flag alone, pausing and resuming at once would leave it as it was, and the old
     * subscription alive.
     */
    private data class Gate(val epoch: Int, val paused: Boolean)

    private class Segment(
        val id: String,
        val startMillis: Long,
        /** The filter was on when it opened, and the rider did not start it. */
        val onTrial: Boolean,
    ) {
        val fixes = mutableListOf<Fix>()
        val events = mutableListOf<RideEvent>()
        val filter = FixFilter()
        var detector = MotionDetector()
        val motion = MutableStateFlow(Motion(MotionState.STOPPED, longStop = false))
        var lastFix: Fix? = null
        var distanceMeters = 0.0
        var pressureHpa: Double? = null
        val gate = MutableStateFlow(Gate(epoch = 0, paused = false))
        var acceptedFixes = 0

        /** [distanceMeters] plus what was ridden while paused, measured from fix to fix. */
        var odometerMeters = 0.0
        var pausedMillis = 0L
        var pausedSinceMillis: Long? = null

        /** The next leg is the one across the pause: not recorded, so not in [distanceMeters]. */
        var skipNextLeg = false

        /** What was missing when it was last looked at, so each loss is marked once. */
        var missing: MarkerKind? = null

        /** A spot the rider marked keeps the ride, however short. */
        var spotMarked = false
    }

    /** The settings are watched for as long as the session lasts, with a ride or without one. */
    private class Session(val scope: CoroutineScope, val info: RideSessionInfo) {
        var watcher: Job? = null

        /** Null until the first reading. */
        var logEnabled: Boolean? = null
    }

    private sealed interface Phase {
        data object NoSession : Phase

        /** Waiting for the settings. Nothing is open yet, so [job] has no other owner than this. */
        class Starting(val segmentId: String, val job: Job, val last: LiveRide?, val startsNewRide: Boolean) : Phase

        class Active(val segment: Segment, val job: Job) : Phase

        class Halted(val halt: RideHalt) : Phase
    }

    private val _live = MutableStateFlow<LiveRide?>(null)

    /** The ride being recorded, or null when nothing is. */
    override val live: StateFlow<LiveRide?> = _live.asStateFlow()

    private val _halted = MutableStateFlow<RideHalt?>(null)

    override val halted: StateFlow<RideHalt?> = _halted.asStateFlow()

    private var session: Session? = null
    private var phase: Phase = Phase.NoSession
    private val segment: Segment? get() = (phase as? Phase.Active)?.segment

    fun start(scope: CoroutineScope, session: RideSessionInfo) {
        stop(reason = "REPLACED")
        val opened = Session(scope, session)
        this.session = opened
        begin(opened, last = null, startsNewRide = false)
        opened.watcher = scope.launch { watchSettings(opened) }
    }

    /** Hands over what is pending and the close, and forgets the session. Never suspends. */
    fun stop(reason: String?) {
        session?.watcher?.cancel()
        session = null
        cancelStarting(Phase.NoSession)
        closeSegment(CloseKind.SESSION_CLOSED, reason, halt = null)
        enter(Phase.NoSession)
    }

    override fun pause(): Boolean {
        val current = segment ?: return false
        if (current.gate.value.paused) return false
        current.gate.value = Gate(current.gate.value.epoch + 1, paused = true)
        current.pausedSinceMillis = clock()
        mark(current, MarkerKind.RIDER_PAUSED, fixIndex = current.acceptedFixes)
        // At once, so the boundary is in the store's queue before any later fix.
        flush(current)
        // Neither an old pressure nor the slow sampling of a long stop outlives the pause. The filter
        // and the last fix stay: the track's time cannot go back.
        current.pressureHpa = null
        current.detector = MotionDetector()
        current.motion.value = Motion(MotionState.STOPPED, longStop = false)
        publish(current, LiveRideStatus.PAUSED)
        return true
    }

    override fun resume(): Boolean {
        val current = segment ?: return false
        val since = current.pausedSinceMillis ?: return false
        // Before anything else that may be missing, or the ride would stay open only to close as soon
        // as the signal came back.
        if (batteryIsCritical()) {
            closeLowBattery(current)
            return false
        }
        current.gate.value = Gate(current.gate.value.epoch + 1, paused = false)
        current.pausedMillis += (clock() - since).coerceAtLeast(0L)
        current.pausedSinceMillis = null
        current.skipNextLeg = current.lastFix != null
        mark(current, MarkerKind.RIDER_RESUMED)
        publish(current, statusOf(current, missing(conditions.locationGranted.value, conditions.gnssAvailable.value)))
        return true
    }

    override fun markSpot(): Boolean {
        val current = segment ?: return false
        if (current.lastFix == null) return false
        mark(current, MarkerKind.RIDER_BOOKMARK)
        current.spotMarked = true
        return true
    }

    override fun endAndSave(): Boolean {
        val hadFix = (segment ?: return false).lastFix != null
        closeSegment(CloseKind.RIDER_ENDED, reason = null, halt = RideHaltCause.RIDER)
        return hadFix
    }

    override fun startNew(): String? {
        val session = session ?: return null
        val halted = phase as? Phase.Halted ?: return null
        if (!session.scope.isActive || session.logEnabled != true || batteryIsCritical()) return null
        return begin(session, halted.halt.last, startsNewRide = true)
    }

    private fun batteryIsCritical(): Boolean =
        conditions.battery.value.let { SamplingPolicy.isCritical(it.charging, it.percent) }

    /** The only way to change [phase]: [halted] always goes with it. */
    private fun enter(next: Phase) {
        phase = next
        _halted.value = (next as? Phase.Halted)?.halt
    }

    /** Takes the phase before its job runs: a job that starts always has an owner to cancel it. */
    private fun begin(session: Session, last: LiveRide?, startsNewRide: Boolean): String {
        lateinit var starting: Phase.Starting
        val job = session.scope.launch(start = CoroutineStart.LAZY) { record(session.info, starting) }
        starting = Phase.Starting(newId(), job, last, startsNewRide)
        enter(starting)
        job.start()
        return starting.segmentId
    }

    private fun cancelStarting(next: Phase) {
        val starting = phase as? Phase.Starting ?: return
        enter(next)
        starting.job.cancel()
    }

    private suspend fun watchSettings(session: Session) {
        settings.map { it.enabled }.distinctUntilChanged().collect { enabled ->
            session.logEnabled = enabled
            if (enabled) return@collect
            (phase as? Phase.Starting)?.let { cancelStarting(Phase.Halted(RideHalt(RideHaltCause.LOG_OFF, it.last))) }
            closeSegment(CloseKind.SESSION_CLOSED, reason = "RIDE_LOG_OFF", halt = RideHaltCause.LOG_OFF)
        }
    }

    private suspend fun record(session: RideSessionInfo, starting: Phase.Starting) = coroutineScope {
        val initial = settings.first()
        // From here to the open nothing suspends: whoever moved the phase on meanwhile wins.
        if (phase !== starting) return@coroutineScope
        if (!initial.enabled) {
            Log.i("Ride log is off, session #%d is not recorded", session.sessionId)
            enter(Phase.Halted(RideHalt(RideHaltCause.LOG_OFF, starting.last)))
            return@coroutineScope
        }
        val current = Segment(starting.segmentId, clock(), onTrial = !starting.startsNewRide && initial.minimumMeters > 0)
        enter(Phase.Active(current, starting.job))
        sink.submit(
            RideCommand.Open(
                current.id,
                session.sessionId,
                session.vehicleAddress,
                session.vehicleName,
                current.startMillis,
                if (starting.startsNewRide) 0L else initial.mergeWindowMillis,
                startsNewRide = starting.startsNewRide,
                onTrial = current.onTrial,
            )
        )
        publish(current, LiveRideStatus.WAITING_FOR_FIX)
        Log.i("Ride segment %s recording for session #%d", current.id, session.sessionId)

        launch {
            while (true) {
                delay(BATCH_MILLIS)
                flush(current)
            }
        }
        launch { signals.markers.collect { mark(current, it) } }
        launch {
            // The place name flips between neighbouring towns on the same reading: only the weather counts.
            signals.weather.filterNotNull().map(::reading).distinctUntilChanged { a, b -> a.celsius == b.celsius && a.condition == b.condition }.collect { reading ->
                if (segment !== current) return@collect
                current.events += RideEvent.Weather(
                    clock(),
                    current.lastFix?.latitude,
                    current.lastFix?.longitude,
                    reading.celsius,
                    reading.condition,
                    reading.caption,
                    reading.place,
                )
            }
        }

        // Re-evaluated whenever the permission, the provider or the service type changes, so turning
        // the GPS on or granting precise location mid-ride starts the fixes without anything else moving.
        combine(conditions.locationGranted, conditions.gnssAvailable, current.gate) { granted, gnss, gate -> missing(granted, gnss) to gate }
            .distinctUntilChanged()
            .collectLatest { (missing, gate) ->
            // One from before a pause or a resume can still arrive; the one with the gate of now comes behind.
            if (segment !== current || gate != current.gate.value) return@collectLatest
            if (gate.paused) {
                publish(current, LiveRideStatus.PAUSED)
                return@collectLatest
            }
            if (missing != null && missing != current.missing) mark(current, missing)
            current.missing = missing
            publish(current, statusOf(current, missing))
            if (missing != null) return@collectLatest
            coroutineScope {
            // The barometer only runs while fixes can be asked for: a session that cannot record pays nothing.
            launch { pressure.readings().collect { if (isTaking(current, gate)) current.pressureHpa = it } }
            combine(
                settings.map { it.gnssMode }.distinctUntilChanged(),
                conditions.battery,
                conditions.screenOn,
                current.motion,
            ) { mode, battery, screenOn, motion ->
                SamplingPolicy.decide(
                    SamplingInput(
                        mode = mode,
                        charging = battery.charging,
                        batteryPercent = battery.percent,
                        motion = motion.state,
                        stoppedForMillis = if (motion.longStop) SamplingPolicy.LONG_STOP_MILLIS else 0L,
                        screenOn = screenOn,
                    )
                )
            }.distinctUntilChanged().collectLatest { decision ->
                if (!isTaking(current, gate)) return@collectLatest
                when (decision) {
                    SamplingDecision.CloseLowBattery -> closeLowBattery(current)
                    is SamplingDecision.Request -> {
                        current.events += RideEvent.SamplingChanged(
                            clock(),
                            current.lastFix?.latitude,
                            current.lastFix?.longitude,
                            decision.request,
                        )
                        positions.fixes(decision.request).collect { onFix(current, gate, it) }
                    }
                }
            }
            }
        }
    }

    /** False for whatever was asked for before the last pause or resume, and while paused. */
    private fun isTaking(current: Segment, gate: Gate): Boolean =
        segment === current && !gate.paused && gate == current.gate.value

    /** What keeps the receiver from being asked, the permission first. */
    private fun missing(granted: Boolean, gnss: Boolean): MarkerKind? = when {
        !granted -> MarkerKind.LOCATION_NEEDS_APP
        !gnss -> MarkerKind.GNSS_DISABLED
        else -> null
    }

    private fun statusOf(current: Segment, missing: MarkerKind?): LiveRideStatus = when {
        missing == MarkerKind.LOCATION_NEEDS_APP -> LiveRideStatus.LOCATION_NEEDS_APP
        missing != null -> LiveRideStatus.GNSS_OFF
        current.lastFix == null -> LiveRideStatus.WAITING_FOR_FIX
        else -> LiveRideStatus.RECORDING
    }

    private fun onFix(current: Segment, gate: Gate, raw: Fix) {
        if (!isTaking(current, gate)) return
        val fix = if (raw.pressureHpa == null && current.pressureHpa != null) raw.copy(pressureHpa = current.pressureHpa) else raw
        if (current.filter.accept(fix) != FixVerdict.ACCEPTED) return
        val state = current.detector.update(fix)
        val longStop = state == MotionState.STOPPED &&
            current.detector.stoppedForMillis(fix.timeMillis) >= SamplingPolicy.LONG_STOP_MILLIS
        current.motion.value = Motion(state, longStop)
        current.lastFix?.let {
            val leg = Distance.legMeters(it, fix)
            current.odometerMeters += leg
            if (!current.skipNextLeg) current.distanceMeters += leg
        }
        current.skipNextLeg = false
        current.acceptedFixes++
        current.lastFix = fix
        current.fixes += fix
        publish(current, LiveRideStatus.RECORDING)
        if (current.fixes.size >= BATCH_FIXES) flush(current)
    }

    private fun mark(current: Segment, kind: MarkerKind, fixIndex: Int? = null) {
        if (segment !== current) return
        current.events += RideEvent.Marker(clock(), current.lastFix?.latitude, current.lastFix?.longitude, kind, fixIndex)
    }

    private fun flush(current: Segment) {
        if (segment !== current) return
        if (current.fixes.isEmpty() && current.events.isEmpty()) return
        sink.submit(RideCommand.Append(current.id, current.fixes.toList(), current.events.toList()))
        current.fixes.clear()
        current.events.clear()
    }

    private fun closeLowBattery(current: Segment) {
        mark(current, MarkerKind.LOW_BATTERY)
        Log.w("Battery critical, closing ride segment %s", current.id)
        closeSegment(CloseKind.LOW_BATTERY, reason = null, halt = RideHaltCause.LOW_BATTERY)
    }

    /**
     * Hands over the ride in progress and cancels its job, and only that: the session goes on. [halt]
     * is null when the session closes too. It is set before [live] is cleared, so nobody takes a ride
     * that is closing for one about to start.
     */
    private fun closeSegment(kind: CloseKind, reason: String?, halt: RideHaltCause?) {
        val active = phase as? Phase.Active ?: return
        val current = active.segment
        val end = clock()
        flush(current)
        sink.submit(RideCommand.Close(current.id, kind, reason, end, canBeShort = current.onTrial && halt == null && !current.spotMarked))
        val last = _live.value?.let { it.copy(pausedSinceMillis = it.pausedSinceMillis ?: end) }
        enter(if (halt == null) Phase.NoSession else Phase.Halted(RideHalt(halt, last)))
        _live.value = null
        active.job.cancel()
        Log.i("Ride segment %s handed over for closing (%s), %.1f km", current.id, kind, current.distanceMeters / 1_000.0)
    }

    private fun publish(current: Segment, status: LiveRideStatus) {
        if (segment !== current) return
        _live.value = LiveRide(
            segmentId = current.id,
            startMillis = current.startMillis,
            distanceMeters = current.distanceMeters,
            status = status,
            pausedMillis = current.pausedMillis,
            pausedSinceMillis = current.pausedSinceMillis,
            odometerMeters = current.odometerMeters,
        )
    }

    private data class Reading(
        val celsius: Double,
        val condition: WeatherConditionType,
        val caption: WmoCaption,
        val place: String?,
    )

    private fun reading(info: WeatherInfo): Reading {
        val celsius = if (info.temperatureUnit.contains('F')) {
            ((info.temperature - 32) * 5.0 / 9.0 * 10).roundToInt() / 10.0
        } else {
            info.temperature.toDouble()
        }
        return Reading(celsius, info.type, info.caption, info.locationName.takeIf(String::isNotBlank))
    }

    companion object {
        const val BATCH_MILLIS = 10_000L
        const val BATCH_FIXES = 20
    }
}
