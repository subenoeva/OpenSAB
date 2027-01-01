package com.opensab.domain.ride

import kotlinx.coroutines.awaitCancellation
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideRecorderTest {

    private class FakePositions : RidePositionSource {
        val requests = mutableListOf<GnssRequest>()
        var active = 0
        val emitted = MutableSharedFlow<Fix>(extraBufferCapacity = 256)

        override fun fixes(request: GnssRequest): Flow<Fix> = flow {
            requests += request
            active++
            try {
                emitted.collect { emit(it) }
            } finally {
                active--
            }
        }
    }

    private val origin = LatLon(42.5, -8.8)
    private val positions = FakePositions()
    private val battery = MutableStateFlow(BatteryState(percent = 40, charging = false))
    private val screenOn = MutableStateFlow(true)
    private val granted = MutableStateFlow(true)
    private val gnssOn = MutableStateFlow(true)
    private var pressureCollectors = 0
    private val pressures = MutableSharedFlow<Double>(extraBufferCapacity = 16)
    private val weather = MutableStateFlow<WeatherInfo?>(null)
    private val markers = MutableSharedFlow<MarkerKind>(extraBufferCapacity = 16)
    private val settings = MutableStateFlow(RideSettings())
    private val commands = mutableListOf<RideCommand>()
    private val session = RideSessionInfo(sessionId = 7, vehicleAddress = "F8:55", vehicleName = "CB650R")

    private var ids = 0
    private fun nextId() = (if (ids == 0) "seg" else "seg$ids").also { ids++ }

    private fun TestScope.recorder(
        rideSettings: Flow<RideSettings> = settings,
        fixSource: RidePositionSource = positions,
    ) = RideRecorder(
        sink = { commands += it },
        positions = fixSource,
        pressure = { flow { pressureCollectors++; try { pressures.collect { emit(it) } } finally { pressureCollectors-- } } },
        conditions = DeviceConditions(battery, screenOn, granted, gnssOn),
        signals = RideSignals(weather, markers),
        settings = rideSettings,
        clock = { T0 + testScheduler.currentTime },
        newId = ::nextId,
    )

    private fun riding(count: Int, fromSecond: Long = 0) =
        (0 until count).map { fixAt(fromSecond + it, east(origin, (fromSecond + it) * 10.0), speed = 10.0) }

    private val appends get() = commands.filterIsInstance<RideCommand.Append>()
    private val events get() = appends.flatMap { it.events }

    @Test
    fun liveDistanceIgnoresStationaryDrift() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        val origin = LatLon(42.5, -8.8)
        positions.emitted.emit(fixAt(0, origin, speed = 0.0))
        positions.emitted.emit(fixAt(1, east(origin, 4.0), speed = 0.0))
        runCurrent()

        assertEquals(0.0, recorder.live.value!!.distanceMeters, 0.0)
    }

    @Test
    fun startingOpensASegmentForTheSession() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        assertEquals(RideCommand.Open("seg", 7, "F8:55", "CB650R", T0, 15 * 60_000L), commands.first())
    }

    @Test
    fun twentyFiveFixesAreDeliveredInTwoBatches() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        riding(25).forEach { positions.emitted.emit(it) }
        runCurrent()
        assertEquals(listOf(20), appends.map { it.fixes.size })

        advanceTimeBy(10_001)
        assertEquals(listOf(20, 5), appends.map { it.fixes.size })
    }

    @Test
    fun aRejectedFixNeverReachesTheStore() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        positions.emitted.emit(fixAt(0, origin, accuracy = 80.0))
        runCurrent()
        advanceTimeBy(10_001)

        assertEquals(0, appends.sumOf { it.fixes.size })
    }

    @Test
    fun lowBatteryAsksForANewRequestAndRecordsIt() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        battery.value = BatteryState(percent = 12, charging = false)
        runCurrent()
        advanceTimeBy(10_001)

        assertEquals(listOf(1_000L, 3_000L), positions.requests.map { it.intervalMillis })
        assertEquals(
            positions.requests,
            events.filterIsInstance<RideEvent.SamplingChanged>().map { it.request }
        )
        assertEquals(1, positions.active)
    }

    @Test
    fun criticalBatteryClosesTheSegmentAndStopsAsking() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(3).forEach { positions.emitted.emit(it) }
        runCurrent()

        battery.value = BatteryState(percent = 4, charging = false)
        runCurrent()

        val close = commands.last() as RideCommand.Close
        assertEquals(CloseKind.LOW_BATTERY, close.kind)
        assertEquals(3, appends.sumOf { it.fixes.size })
        assertTrue(MarkerKind.LOW_BATTERY in events.filterIsInstance<RideEvent.Marker>().map { it.kind })
        assertEquals(0, positions.active)
        assertNull(recorder.live.value)
    }

    @Test
    fun liveFollowsTheRide() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        assertEquals(LiveRideStatus.WAITING_FOR_FIX, recorder.live.value!!.status)

        riding(11).forEach { positions.emitted.emit(it) }
        runCurrent()

        assertEquals(LiveRideStatus.RECORDING, recorder.live.value!!.status)
        assertEquals(100.0, recorder.live.value!!.distanceMeters, 0.01)
    }

    @Test
    fun eachNewWeatherReadingIsOneEventInCelsius() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        val reading = WeatherInfo(locationName = "A Illa", temperature = 68, temperatureUnit = "°F", type = WeatherConditionType.CLEAR)
        weather.value = reading
        runCurrent()
        weather.value = reading.copy(timestamp = reading.timestamp + 1)
        runCurrent()
        advanceTimeBy(10_001)

        val recorded = events.filterIsInstance<RideEvent.Weather>()
        assertEquals(1, recorded.size)
        assertEquals(20.0, recorded.single().celsius, 1e-9)
        assertEquals("A Illa", recorded.single().place)
    }

    @Test
    fun aReadingThatOnlyRenamesThePlaceIsNoNewEvent() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        val reading = WeatherInfo(locationName = "Fisterra", temperature = 12, temperatureUnit = "°C", type = WeatherConditionType.CLOUDY)
        weather.value = reading
        runCurrent()
        weather.value = reading.copy(locationName = "Corcubión", timestamp = reading.timestamp + 1)
        runCurrent()
        weather.value = reading.copy(temperature = 11, timestamp = reading.timestamp + 2)
        runCurrent()
        advanceTimeBy(10_001)

        val recorded = events.filterIsInstance<RideEvent.Weather>()
        assertEquals(listOf(12.0, 11.0), recorded.map { it.celsius })
    }

    @Test
    fun aMarkerCarriesThePositionOfTheLastFix() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()
        positions.emitted.emit(fixAt(0, origin, speed = 10.0))
        runCurrent()

        markers.emit(MarkerKind.CALL_INCOMING)
        runCurrent()
        advanceTimeBy(10_001)

        val marker = events.filterIsInstance<RideEvent.Marker>().single()
        assertEquals(MarkerKind.CALL_INCOMING, marker.kind)
        assertEquals(42.5, marker.latitude!!, 1e-9)
    }

    @Test
    fun stoppingDeliversWhatIsPendingAndCloses() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(3).forEach { positions.emitted.emit(it) }
        runCurrent()

        recorder.stop("DISCONNECT")
        runCurrent()

        assertEquals(3, (commands[commands.size - 2] as RideCommand.Append).fixes.size)
        assertEquals(RideCommand.Close("seg", CloseKind.SESSION_CLOSED, "DISCONNECT", T0), commands.last())
        assertEquals(0, positions.active)
        assertNull(recorder.live.value)
    }

    @Test
    fun withoutTheGrantNoFixIsAskedForUntilItArrives() = runTest {
        granted.value = false
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()

        assertEquals(emptyList<GnssRequest>(), positions.requests)
        assertEquals(LiveRideStatus.LOCATION_NEEDS_APP, recorder.live.value!!.status)

        granted.value = true
        runCurrent()
        advanceTimeBy(10_001)

        assertEquals(1, positions.requests.size)
        assertEquals(MarkerKind.LOCATION_NEEDS_APP, events.filterIsInstance<RideEvent.Marker>().first().kind)
    }

    @Test
    fun aDisabledLogRecordsNothing() = runTest {
        settings.value = RideSettings(enabled = false)
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()

        assertEquals(emptyList<RideCommand>(), commands)
        assertEquals(emptyList<GnssRequest>(), positions.requests)
        assertNull(recorder.live.value)
    }

    @Test
    fun turningTheLogOffMidRideClosesTheSegment() = runTest {
        recorder().start(backgroundScope, session)
        runCurrent()

        settings.value = RideSettings(enabled = false)
        runCurrent()

        assertEquals(CloseKind.SESSION_CLOSED, (commands.last() as RideCommand.Close).kind)
        assertEquals(0, positions.active)
    }

    @Test
    fun withTheGpsOffTheSegmentIsMarkedAndAsksForFixesOnceItIsTurnedOn() = runTest {
        gnssOn.value = false
        recorder().start(backgroundScope, session)
        runCurrent()

        assertEquals(0, positions.active)
        gnssOn.value = true
        runCurrent()
        assertEquals(1, positions.active)
        advanceTimeBy(10_001)
        assertTrue(events.any { it is RideEvent.Marker && it.kind == MarkerKind.GNSS_DISABLED })
    }

    @Test
    fun theBarometerIsReadOnlyWhileFixesCanBeAskedFor() = runTest {
        granted.value = false
        recorder().start(backgroundScope, session)
        runCurrent()

        assertEquals(0, pressureCollectors)
        granted.value = true
        runCurrent()
        assertEquals(1, pressureCollectors)
    }

    @Test
    fun aRideCanStartAfterTheRiderEndsOne() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(5).forEach { positions.emitted.emit(it) }
        runCurrent()

        assertTrue(recorder.endAndSave())
        assertNull(recorder.live.value)
        assertEquals(RideHaltCause.RIDER, recorder.halted.value?.cause)
        assertEquals(RideCommand.Close("seg", CloseKind.RIDER_ENDED, null, T0), commands.last())

        val id = recorder.startNew()
        runCurrent()
        assertEquals("seg1", id)
        assertEquals(id, recorder.live.value?.segmentId)
        assertNull(recorder.halted.value)
        assertTrue(opens.last().startsNewRide)
        assertEquals(0L, opens.last().mergeWindowMillis)
        assertEquals("only the new ride asks for fixes", 1, positions.active)
        assertEquals(1, pressureCollectors)
    }

    @Test
    fun theRideThatEndedStaysAsItWas() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(5).forEach { positions.emitted.emit(it) }
        advanceTimeBy(60_000)
        recorder.endAndSave()
        advanceTimeBy(60_000)

        val last = recorder.halted.value!!.last!!
        assertEquals("seg", last.segmentId)
        assertEquals(40.0, last.distanceMeters, 0.01)
        assertEquals(60_000L, last.elapsedActiveMillis(T0 + testScheduler.currentTime))
    }

    @Test
    fun theLogTurnedOffBeforeTheFirstReadingOpensNothing() = runTest {
        val late = MutableSharedFlow<RideSettings>(replay = 1)
        val recorder = recorder(late)
        recorder.start(backgroundScope, session)
        runCurrent()
        assertNull(recorder.live.value)
        assertNull(recorder.halted.value)

        late.emit(RideSettings(enabled = false))
        runCurrent()
        assertEquals(RideHalt(RideHaltCause.LOG_OFF, last = null), recorder.halted.value)
        assertEquals(emptyList<RideCommand>(), commands)
        assertEquals(0, positions.active)
        assertEquals(0, pressureCollectors)
        assertEquals("only the session still reads the settings", 1, late.subscriptionCount.value)

        late.emit(RideSettings(enabled = true))
        runCurrent()
        assertEquals("it does not start by itself", emptyList<RideCommand>(), commands)
        val id = recorder.startNew()
        runCurrent()
        assertEquals(id, recorder.live.value?.segmentId)
    }

    @Test
    fun aSessionThatClosesBeforeTheFirstReadingLeavesNothingBehind() = runTest {
        val late = MutableSharedFlow<RideSettings>(replay = 1)
        val recorder = recorder(late)
        recorder.start(backgroundScope, session)
        runCurrent()

        recorder.stop("DISCONNECT")
        runCurrent()
        assertEquals(0, late.subscriptionCount.value)
        late.emit(RideSettings(enabled = true))
        runCurrent()

        assertEquals(emptyList<RideCommand>(), commands)
        assertNull(recorder.live.value)
        assertNull(recorder.halted.value)
    }

    @Test
    fun aSecondStartWhileTheFirstIsPendingIsRefused() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.endAndSave()

        assertEquals("seg1", recorder.startNew())
        assertNull(recorder.startNew())
        runCurrent()
        assertNull(recorder.startNew())
        assertEquals(listOf("seg", "seg1"), opens.map { it.segmentId })
    }

    @Test
    fun theLogTurnedOffWhileANewRideIsAboutToStartKeepsTheOneThatEnded() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.endAndSave()
        val ended = recorder.halted.value!!.last

        recorder.startNew()
        settings.value = RideSettings(enabled = false)
        runCurrent()

        assertEquals(listOf("seg"), opens.map { it.segmentId })
        assertEquals(RideHalt(RideHaltCause.LOG_OFF, ended), recorder.halted.value)
    }

    @Test
    fun nothingStartsWithoutASession() = runTest {
        val recorder = recorder()
        assertNull(recorder.startNew())

        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.endAndSave()
        recorder.stop("DISCONNECT")
        assertNull(recorder.startNew())
        runCurrent()
        assertEquals(1, opens.size)
    }

    @Test
    fun nothingStartsOnceTheSessionScopeIsGone() = runTest {
        val recorder = recorder()
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
        recorder.start(scope, session)
        runCurrent()
        recorder.endAndSave()

        scope.cancel()
        assertNull(recorder.startNew())
        assertEquals(RideHaltCause.RIDER, recorder.halted.value?.cause)
    }

    @Test
    fun aNewRideNeedsBattery() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()

        recorder.endAndSave()
        battery.value = BatteryState(percent = 5, charging = false)
        assertNull(recorder.startNew())
        battery.value = BatteryState(percent = 5, charging = true)
        assertEquals("seg1", recorder.startNew())
        runCurrent()

        recorder.endAndSave()
        battery.value = BatteryState(percent = 6, charging = false)
        assertEquals("seg2", recorder.startNew())
    }

    @Test
    fun aRideClosedByTheBatteryCanStartAgainOnceItRecovers() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(3).forEach { positions.emitted.emit(it) }
        battery.value = BatteryState(percent = 4, charging = false)
        runCurrent()

        assertEquals(RideHaltCause.LOW_BATTERY, recorder.halted.value?.cause)
        assertEquals("seg", recorder.halted.value?.last?.segmentId)

        battery.value = BatteryState(percent = 30, charging = false)
        runCurrent()
        assertEquals("it does not start by itself", 1, opens.size)
        assertEquals("seg1", recorder.startNew())
        runCurrent()
        assertEquals(1, positions.active)
    }

    @Test
    fun endingARideWithoutFixesClosesItAndSaysNothingWasSaved() = runTest {
        val recorder = recorder()
        assertFalse(recorder.endAndSave())
        recorder.start(backgroundScope, session)
        assertFalse("it has not opened yet", recorder.endAndSave())
        runCurrent()
        assertEquals("seg", recorder.live.value?.segmentId)

        assertFalse(recorder.endAndSave())
        assertEquals(RideCommand.Close("seg", CloseKind.RIDER_ENDED, null, T0), commands.last())
        assertEquals(RideHaltCause.RIDER, recorder.halted.value?.cause)
    }

    @Test
    fun turningTheLogOffAndOnWaitsForTheRiderToStart() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()

        settings.value = RideSettings(enabled = false)
        runCurrent()
        assertEquals(RideCommand.Close("seg", CloseKind.SESSION_CLOSED, "RIDE_LOG_OFF", T0), commands.last())
        assertEquals(RideHaltCause.LOG_OFF, recorder.halted.value?.cause)
        assertNull(recorder.startNew())

        settings.value = RideSettings(enabled = true)
        runCurrent()
        assertEquals(1, opens.size)
        assertEquals("seg1", recorder.startNew())
        runCurrent()
        assertEquals("seg1", recorder.live.value?.segmentId)
    }

    @Test
    fun closingTheSessionForgetsTheStoppedRide() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.endAndSave()
        val closed = commands.size

        recorder.stop("DISCONNECT")
        assertNull(recorder.live.value)
        assertNull(recorder.halted.value)
        assertEquals("the ride was closed already", closed, commands.size)
    }

    @Test
    fun aSessionReplacedWhileStartingLeavesOneSegment() = runTest {
        val late = MutableSharedFlow<RideSettings>(replay = 1)
        val recorder = recorder(late)
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.start(backgroundScope, session.copy(sessionId = 8))
        late.emit(RideSettings())
        runCurrent()

        assertEquals(listOf(8L), opens.map { it.sessionId })
        assertFalse(opens.single().startsNewRide)
        assertEquals(1, positions.active)
    }

    @Test
    fun whatWasOnItsWayToAClosedRideDoesNotReachTheNext() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()

        markers.emit(MarkerKind.CALL_INCOMING)
        weather.value = WeatherInfo(locationName = "A Illa", temperature = 20, temperatureUnit = "°C", type = WeatherConditionType.CLEAR)
        recorder.endAndSave()
        weather.value = null
        recorder.startNew()
        runCurrent()
        advanceTimeBy(10_001)

        assertEquals(RideCommand.Close("seg", CloseKind.RIDER_ENDED, null, T0), commands.last { it.segmentIdOrNull() == "seg" })
        assertTrue(events.none { it is RideEvent.Weather || it is RideEvent.Marker })
    }

    private val filtered = RideSettings(minimumDistance = RideMinimumDistance.SHORT)
    private val lastClose get() = commands.last() as RideCommand.Close

    @Test
    fun aRideOfTheSessionStartsOnTrialAndCanEndShort() = runTest {
        settings.value = filtered
        val recorder = ridingFor(3)
        assertTrue(opens.single().onTrial)

        recorder.stop("DISCONNECT")

        assertEquals(RideCommand.Close("seg", CloseKind.SESSION_CLOSED, "DISCONNECT", T0, canBeShort = true), commands.last())
    }

    @Test
    fun withTheFilterOffNothingIsOnTrial() = runTest {
        val recorder = ridingFor(3)
        assertFalse(opens.single().onTrial)

        recorder.stop("DISCONNECT")

        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aRideTheRiderStartedIsNeverOnTrial() = runTest {
        settings.value = filtered
        val recorder = ridingFor(3)
        recorder.endAndSave()
        assertEquals("seg1", recorder.startNew())
        runCurrent()
        assertEquals(listOf(true, false), opens.map { it.onTrial })

        recorder.stop("DISCONNECT")

        assertEquals("seg1", lastClose.segmentId)
        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aRideTheRiderEndedCannotBeShort() = runTest {
        settings.value = filtered
        ridingFor(3).endAndSave()

        assertEquals(CloseKind.RIDER_ENDED, lastClose.kind)
        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aRideTheBatteryEndedCannotBeShort() = runTest {
        settings.value = filtered
        ridingFor(3)
        battery.value = BatteryState(percent = 4, charging = false)
        runCurrent()

        assertEquals(CloseKind.LOW_BATTERY, lastClose.kind)
        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aRideEndedByTurningTheLogOffCannotBeShort() = runTest {
        settings.value = filtered
        ridingFor(3)
        settings.value = filtered.copy(enabled = false)
        runCurrent()

        assertEquals("RIDE_LOG_OFF", lastClose.reason)
        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aMarkedSpotKeepsTheRide() = runTest {
        settings.value = filtered
        val recorder = ridingFor(1)
        assertTrue(recorder.markSpot())

        recorder.stop("DISCONNECT")

        assertFalse(lastClose.canBeShort)
    }

    @Test
    fun aSpotThatWasNotMarkedKeepsNothing() = runTest {
        settings.value = filtered
        val recorder = ridingFor(0)
        assertFalse(recorder.markSpot())
        riding(1).forEach { positions.emitted.emit(it) }
        runCurrent()

        recorder.stop("DISCONNECT")

        assertTrue(lastClose.canBeShort)
    }

    @Test
    fun pausingIsNoReasonToKeepARide() = runTest {
        settings.value = filtered
        val recorder = ridingFor(1)
        assertTrue(recorder.pause())
        assertTrue(recorder.resume())

        recorder.stop("DISCONNECT")

        assertTrue(lastClose.canBeShort)
    }

    @Test
    fun theFilterTurnedOnMidRideWaitsForTheNext() = runTest {
        val recorder = ridingFor(3)
        settings.value = RideSettings(minimumDistance = RideMinimumDistance.LONG)
        runCurrent()

        recorder.stop("DISCONNECT")

        assertFalse(lastClose.canBeShort)
    }

    private val opens get() = commands.filterIsInstance<RideCommand.Open>()

    private fun RideCommand.segmentIdOrNull() = when (this) {
        is RideCommand.Open -> segmentId
        is RideCommand.Append -> segmentId
        is RideCommand.Close -> segmentId
        else -> null
    }

    private suspend fun TestScope.ridingFor(count: Int, recorder: RideRecorder = recorder()): RideRecorder {
        recorder.start(backgroundScope, session)
        runCurrent()
        riding(count).forEach { positions.emitted.emit(it) }
        runCurrent()
        return recorder
    }

    private val marks get() = events.filterIsInstance<RideEvent.Marker>()

    @Test
    fun pausingAndResumingAtOnceRenewsTheSubscription() = runTest {
        val recorder = ridingFor(5)
        val before = positions.requests.size

        assertTrue(recorder.pause())
        assertTrue(recorder.resume())
        runCurrent()

        assertEquals(before + 1, positions.requests.size)
        assertEquals(1, positions.active)
    }

    @Test
    fun aSpotAfterAPauseIsMarkedWhereTheRideGoesOn() = runTest {
        val recorder = ridingFor(5) // up to second 4, 40 m
        val before = recorder.live.value!!
        recorder.pause()
        runCurrent()
        recorder.resume()
        runCurrent()

        val after = fixAt(124, east(origin, 5_040.0), speed = 10.0)
        positions.emitted.emit(after)
        runCurrent()

        val live = recorder.live.value!!
        assertEquals("the fix was accepted", LiveRideStatus.RECORDING, live.status)
        assertEquals(before.distanceMeters, live.distanceMeters, 0.5)
        assertEquals(before.odometerMeters + 5_000.0, live.odometerMeters, 5.0)
        assertTrue(recorder.markSpot())

        positions.emitted.emit(fixAt(125, east(origin, 5_050.0), speed = 10.0))
        advanceTimeBy(10_001)
        val spot = marks.single { it.kind == MarkerKind.RIDER_BOOKMARK }
        assertEquals(after.latitude, spot.latitude!!, 1e-9)
        assertEquals(after.longitude, spot.longitude!!, 1e-9)
        assertTrue(appends.flatMap { it.fixes }.any { it.timeMillis == after.timeMillis })
        assertEquals("only the first leg is left out", before.distanceMeters + 10.0, recorder.live.value!!.distanceMeters, 0.5)
    }

    @Test
    fun aPausedRideStaysOpenAndAsksForNothing() = runTest {
        val recorder = ridingFor(5)
        advanceTimeBy(60_000)

        assertTrue(recorder.pause())
        assertEquals(LiveRideStatus.PAUSED, recorder.live.value!!.status)
        assertEquals(T0 + 60_000, recorder.live.value!!.pausedSinceMillis)
        assertFalse("it is paused already", recorder.pause())
        runCurrent()
        assertEquals(0, positions.active)
        assertEquals(0, pressureCollectors)

        advanceTimeBy(90_000)
        assertEquals(60_000L, recorder.live.value!!.elapsedActiveMillis(T0 + testScheduler.currentTime))
        assertTrue(recorder.resume())
        assertEquals(LiveRideStatus.RECORDING, recorder.live.value!!.status)
        assertEquals(90_000L, recorder.live.value!!.pausedMillis)
        assertNull(recorder.live.value!!.pausedSinceMillis)
        assertFalse("it goes on already", recorder.resume())
        assertTrue(commands.none { it is RideCommand.Close })

        advanceTimeBy(10_001)
        assertEquals(listOf(MarkerKind.RIDER_PAUSED, MarkerKind.RIDER_RESUMED), marks.map { it.kind })
    }

    @Test
    fun thereIsNothingToPauseWithoutARide() = runTest {
        val recorder = recorder()
        assertFalse(recorder.pause())
        recorder.start(backgroundScope, session)
        assertFalse("it has not opened yet", recorder.pause())
        assertFalse(recorder.resume())
        runCurrent()
        recorder.endAndSave()
        assertFalse(recorder.pause())
        assertFalse(recorder.resume())
        assertFalse(recorder.markSpot())
        assertEquals(1, opens.size)
    }

    @Test
    fun thePauseIsHandedOverAtOnceWithEveryFixBeforeIt() = runTest {
        val recorder = ridingFor(25)
        assertEquals("a batch has left already", listOf(20), appends.map { it.fixes.size })

        recorder.pause()
        val pause = appends.last().events.filterIsInstance<RideEvent.Marker>().single()
        assertEquals(MarkerKind.RIDER_PAUSED, pause.kind)
        assertEquals(25, pause.fixIndex)
        assertEquals(25, appends.sumOf { it.fixes.size })

        runCurrent()
        recorder.resume()
        runCurrent()
        riding(3, fromSecond = 30).forEach { positions.emitted.emit(it) }
        advanceTimeBy(10_001)
        recorder.pause()
        assertEquals(listOf(25, 28), marks.filter { it.kind == MarkerKind.RIDER_PAUSED }.map { it.fixIndex })
    }

    @Test
    fun aFixFromBeforeThePauseIsDropped() = runTest {
        // A receiver that still delivers after being told to stop.
        val receivers = mutableListOf<FlowCollector<Fix>>()
        val late = RidePositionSource {
            object : Flow<Fix> {
                override suspend fun collect(collector: FlowCollector<Fix>) {
                    receivers += collector
                    awaitCancellation()
                }
            }
        }
        val recorder = recorder(fixSource = late)
        recorder.start(backgroundScope, session)
        runCurrent()
        receivers.single().emit(fixAt(0, origin, speed = 10.0))

        recorder.pause()
        receivers.single().emit(fixAt(1, east(origin, 10.0), speed = 10.0))
        assertEquals(LiveRideStatus.PAUSED, recorder.live.value!!.status)
        recorder.resume()
        receivers.single().emit(fixAt(2, east(origin, 20.0), speed = 10.0))
        runCurrent()
        receivers.last().emit(fixAt(3, east(origin, 30.0), speed = 10.0))
        advanceTimeBy(10_001)

        assertEquals(2, receivers.size)
        assertEquals(listOf(0L, 3L), appends.flatMap { it.fixes }.map { (it.timeMillis - fixAt(0, origin).timeMillis) / 1_000 })
    }

    @Test
    fun aChangeOnItsWayWhenPausingLeavesNoTrace() {
        // The pause lands at every point of the way from the change to the ride.
        for (lost in listOf(granted, gnssOn)) for (hops in 0..6) runTest {
            commands.clear()
            lost.value = true
            val recorder = ridingFor(3)
            val statuses = mutableListOf<LiveRideStatus?>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { recorder.live.collect { statuses += it?.status } }
            val asked = positions.requests.size

            lost.value = false
            backgroundScope.launch {
                repeat(hops) { yield() }
                recorder.pause()
            }
            runCurrent()
            advanceTimeBy(10_001)

            assertEquals("after $hops", LiveRideStatus.PAUSED, statuses.last())
            assertEquals("after $hops", 1, statuses.dropWhile { it != LiveRideStatus.PAUSED }.size)
            assertEquals("after $hops", MarkerKind.RIDER_PAUSED, marks.last().kind)
            assertEquals("after $hops", asked, positions.requests.size)
            recorder.stop(null)
            lost.value = true
        }
    }

    @Test
    fun aLowBatteryOnItsWayWhenPausingDoesNotCloseThePausedRide() {
        var paused = 0
        for (hops in 0..6) runTest {
            commands.clear()
            battery.value = BatteryState(percent = 40, charging = false)
            val recorder = ridingFor(3)

            battery.value = BatteryState(percent = 5, charging = false)
            backgroundScope.launch {
                repeat(hops) { yield() }
                if (recorder.pause()) paused++ else assertEquals(RideHaltCause.LOW_BATTERY, recorder.halted.value?.cause)
            }
            runCurrent()
            advanceTimeBy(10_001)

            if (MarkerKind.RIDER_PAUSED in marks.map { it.kind }) {
                assertEquals("after $hops", LiveRideStatus.PAUSED, recorder.live.value?.status)
                assertTrue("after $hops", commands.none { it is RideCommand.Close })
            }
            recorder.stop(null)
        }
        assertTrue(paused > 0)
    }

    @Test
    fun aPausedRideOutlastsTheBattery() = runTest {
        val recorder = ridingFor(3)
        recorder.pause()
        runCurrent()

        battery.value = BatteryState(percent = 5, charging = false)
        runCurrent()
        assertEquals(LiveRideStatus.PAUSED, recorder.live.value?.status)
        assertTrue(commands.none { it is RideCommand.Close })
    }

    @Test
    fun resumingWithoutBatteryClosesTheRideWhateverElseIsMissing() {
        for ((location, gnss) in listOf(true to true, false to true, true to false)) runTest {
            commands.clear()
            granted.value = true
            gnssOn.value = true
            battery.value = BatteryState(percent = 40, charging = false)
            val recorder = ridingFor(3)
            recorder.pause()
            granted.value = location
            gnssOn.value = gnss
            battery.value = BatteryState(percent = 5, charging = false)
            runCurrent()

            assertFalse(recorder.resume())
            assertEquals(CloseKind.LOW_BATTERY, (commands.last() as RideCommand.Close).kind)
            assertEquals(listOf(MarkerKind.RIDER_PAUSED, MarkerKind.LOW_BATTERY), marks.map { it.kind })
            assertEquals(RideHaltCause.LOW_BATTERY, recorder.halted.value?.cause)
            assertNull(recorder.live.value)
            recorder.stop(null)
        }
    }

    @Test
    fun resumingSaysWhatIsMissing() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.pause()
        assertTrue(recorder.resume())
        assertEquals(LiveRideStatus.WAITING_FOR_FIX, recorder.live.value!!.status)

        recorder.pause()
        gnssOn.value = false
        assertTrue(recorder.resume())
        assertEquals(LiveRideStatus.GNSS_OFF, recorder.live.value!!.status)

        recorder.pause()
        granted.value = false
        assertTrue(recorder.resume())
        assertEquals("the permission comes first", LiveRideStatus.LOCATION_NEEDS_APP, recorder.live.value!!.status)
    }

    @Test
    fun resumingWithoutTheGrantDoesNotMarkItTwice() = runTest {
        granted.value = false
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        recorder.pause()
        runCurrent()
        recorder.resume()
        runCurrent()
        assertEquals(LiveRideStatus.LOCATION_NEEDS_APP, recorder.live.value!!.status)
        advanceTimeBy(10_001)
        assertEquals(1, marks.count { it.kind == MarkerKind.LOCATION_NEEDS_APP })

        granted.value = true
        runCurrent()
        granted.value = false
        runCurrent()
        advanceTimeBy(10_001)
        assertEquals("it was lost again", 2, marks.count { it.kind == MarkerKind.LOCATION_NEEDS_APP })
    }

    @Test
    fun resumingStartsAfreshAfterALongStop() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        pressures.emit(1_013.0)
        runCurrent()
        (0L..200L step 5).forEach { positions.emitted.emit(fixAt(it, origin, speed = 0.0)); runCurrent() }
        assertEquals("a long stop", 10_000L, positions.requests.last().intervalMillis)

        recorder.pause()
        recorder.resume()
        runCurrent()
        assertEquals(1_000L, positions.requests.last().intervalMillis)
        positions.emitted.emit(fixAt(210, origin, speed = 0.0))
        advanceTimeBy(10_001)

        val fixes = appends.flatMap { it.fixes }
        assertEquals(1_013.0, fixes.first().pressureHpa!!, 0.0)
        assertNull("the barometer was off meanwhile", fixes.last().pressureHpa)
    }

    @Test
    fun aSpotIsMarkedAtTheLastFixAlsoWhilePaused() = runTest {
        val recorder = recorder()
        recorder.start(backgroundScope, session)
        runCurrent()
        assertFalse(recorder.markSpot())

        positions.emitted.emit(fixAt(0, origin, speed = 10.0))
        runCurrent()
        assertTrue(recorder.markSpot())
        recorder.pause()
        assertTrue(recorder.markSpot())
        advanceTimeBy(10_001)

        val spots = marks.filter { it.kind == MarkerKind.RIDER_BOOKMARK }
        assertEquals(listOf(42.5, 42.5), spots.map { it.latitude })
        assertTrue(spots.all { it.fixIndex == null })
    }
}
