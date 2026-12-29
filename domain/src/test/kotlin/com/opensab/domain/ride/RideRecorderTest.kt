package com.opensab.domain.ride

import kotlinx.coroutines.awaitCancellation
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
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
    private val weather = MutableStateFlow<WeatherInfo?>(null)
    private val markers = MutableSharedFlow<MarkerKind>(extraBufferCapacity = 16)
    private val settings = MutableStateFlow(RideSettings())
    private val commands = mutableListOf<RideCommand>()
    private val session = RideSessionInfo(sessionId = 7, vehicleAddress = "F8:55", vehicleName = "CB650R")

    private var ids = 0
    private fun nextId() = (if (ids == 0) "seg" else "seg$ids").also { ids++ }

    private fun TestScope.recorder(rideSettings: Flow<RideSettings> = settings) = RideRecorder(
        sink = { commands += it },
        positions = positions,
        pressure = { flow { pressureCollectors++; try { awaitCancellation() } finally { pressureCollectors-- } } },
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

    private val opens get() = commands.filterIsInstance<RideCommand.Open>()

    private fun RideCommand.segmentIdOrNull() = when (this) {
        is RideCommand.Open -> segmentId
        is RideCommand.Append -> segmentId
        is RideCommand.Close -> segmentId
        else -> null
    }
}
