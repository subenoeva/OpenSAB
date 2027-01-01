package com.opensab.app.e2e

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Every session records the ride, through the controller and the real participant list. */
@OptIn(ExperimentalCoroutinesApi::class)
class RideSessionE2eTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val start = 1_781_429_400_000L

    private fun fixes(fromSecond: Int, count: Int, fromMeters: Double = 0.0) = (0 until count).map {
        val second = fromSecond + it
        Fix(
            timeMillis = start + second * 1_000L,
            latitude = 42.5,
            longitude = -8.8 + (fromMeters + it * 10.0) / 82_000.0,
            speedMps = 10.0,
            horizontalAccuracyMeters = 4.0,
        )
    }

    private suspend fun TestScope.ride(harness: SessionHarness, fixes: List<Fix>) {
        fixes.forEach { harness.ridePositions.emit(it) }
        runCurrent()
    }

    private suspend fun FileRideStore.settled(): List<RideDocument> {
        flush()
        return rides.value
    }

    @Test
    fun `a session that ends leaves a closed segment with its summary`() = runTest {
        val harness = SessionHarness(backgroundScope)
        assertTrue(harness.connect().isSuccess)
        runCurrent()

        ride(harness, fixes(0, 30))
        harness.disconnect()
        runCurrent()

        val ride = harness.rideStore.settled().single()
        val segment = harness.rideStore.load(ride.id)!!.segments.single()
        assertEquals(CloseKind.SESSION_CLOSED, segment.document!!.closeKind)
        assertEquals(30, segment.fixes.size)
        assertTrue(ride.summary!!.distanceMeters > 250.0)
        assertEquals(0, harness.ridePositions.active)
    }

    @Test
    fun `a reconnection within the window continues the same ride`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect()
        runCurrent()
        ride(harness, fixes(0, 10))
        harness.disconnect()
        runCurrent()
        advanceTimeBy(30_000)

        harness.connect()
        runCurrent()
        ride(harness, fixes(40, 10, fromMeters = 100.0))
        harness.disconnect()
        runCurrent()

        assertEquals(2, harness.rideStore.settled().single().segmentIds.size)
    }

    @Test
    fun `with the log off nothing is written`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.updateSettings { it.copy(rides = RideSettings(enabled = false)) }
        harness.connect()
        runCurrent()
        harness.disconnect()
        runCurrent()

        assertEquals(emptyList<RideDocument>(), harness.rideStore.settled())
        assertEquals(0, harness.ridePositions.requests.size)
    }

    @Test
    fun `without the location type no fix is asked for until the service is promoted`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.rideLocationGranted.value = false
        harness.connect()
        runCurrent()
        assertEquals(0, harness.ridePositions.requests.size)

        harness.rideLocationGranted.value = true
        runCurrent()

        assertEquals(1, harness.ridePositions.requests.size)
        assertTrue(harness.sessions.state.value is SabSessionState.Connected)
    }

    private suspend fun SessionHarness.filterShortRides(mergeWindowMinutes: Int) = settings.updateSettings {
        it.copy(rides = RideSettings(minimumDistance = RideMinimumDistance.SHORT, mergeWindowMinutes = mergeWindowMinutes))
    }

    private fun SessionHarness.ridesOnTrial() = rideRoot.resolve(".trials").listFiles().orEmpty().map { it.name }

    @Test
    fun `a short ride of the session leaves nothing behind`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.filterShortRides(mergeWindowMinutes = 0)
        harness.connect()
        runCurrent()
        ride(harness, fixes(0, 30))
        advanceTimeBy(11_000)
        harness.rideStore.flush()
        assertEquals("recorded all the same", 1, harness.ridesOnTrial().size)
        harness.disconnect()
        runCurrent()

        assertEquals(emptyList<RideDocument>(), harness.rideStore.settled())
        assertEquals(emptyList<String>(), harness.ridesOnTrial())
    }

    @Test
    fun `a short ride ended from the handlebar is kept`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.filterShortRides(mergeWindowMinutes = 0)
        onTheRidePage(harness)
        ride(harness, fixes(0, 30))
        press(harness, FunctionId.SELECT, FunctionId.NEXT, FunctionId.SELECT)
        assertNotNull(harness.rideRecorder.halted.value)
        harness.disconnect()
        runCurrent()

        val ride = harness.rideStore.settled().single()
        assertEquals(CloseKind.RIDER_ENDED, harness.rideStore.load(ride.id)!!.segments.single().document!!.closeKind)
    }

    /** Three kilometres, a fix each 100 m. */
    private fun threeKilometres(fromSecond: Int, fromMeters: Double) = (0..30).map {
        Fix(
            timeMillis = start + (fromSecond + it * 5) * 1_000L,
            latitude = 42.5,
            longitude = -8.8 + (fromMeters + it * 100.0) / 82_000.0,
            speedMps = 20.0,
            horizontalAccuracyMeters = 4.0,
        )
    }

    @Test
    fun `a dropped link adds up`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.filterShortRides(mergeWindowMinutes = 15)
        harness.connect()
        runCurrent()
        ride(harness, threeKilometres(0, fromMeters = 0.0))
        harness.disconnect()
        runCurrent()
        assertEquals("not long enough yet", emptyList<RideDocument>(), harness.rideStore.settled())
        assertEquals(1, harness.ridesOnTrial().size)
        advanceTimeBy(60_000)

        harness.connect()
        runCurrent()
        ride(harness, threeKilometres(210, fromMeters = 3_000.0))
        harness.disconnect()
        runCurrent()

        assertEquals(2, harness.rideStore.settled().single().segmentIds.size)
        assertEquals(emptyList<String>(), harness.ridesOnTrial())
    }

    private suspend fun TestScope.press(harness: SessionHarness, vararg keys: FunctionId) = keys.forEach {
        harness.btu.press(it)
        runCurrent()
    }

    private fun SessionHarness.trail() = engine.stack.snapshot().map { it.name }

    /** Connected and on the ride page, opened from the carousel. */
    private suspend fun TestScope.onTheRidePage(harness: SessionHarness = SessionHarness(backgroundScope)): SessionHarness {
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        press(harness, *Array(RootMenuEntry.RIDE.ordinal) { FunctionId.NEXT }, FunctionId.SELECT)
        assertEquals(listOf("RootMenu", "RidePage"), harness.trail())
        return harness
    }

    @Test
    fun aRidePausedMarkedAndEndedFromTheHandlebarIsTwoRidesOnDisk() = runTest {
        val harness = onTheRidePage()
        ride(harness, fixes(0, 10))

        press(harness, FunctionId.BACK)
        assertEquals(LiveRideStatus.PAUSED, harness.rideRecorder.live.value?.status)
        // Five kilometres on a trailer, in two minutes.
        ride(harness, fixes(60, 5, fromMeters = 2_500.0))
        press(harness, FunctionId.BACK)
        ride(harness, fixes(129, 10, fromMeters = 5_090.0))

        press(harness, FunctionId.SELECT, FunctionId.SELECT)
        assertEquals("marking comes back to the ride", listOf("RootMenu", "RidePage"), harness.trail())
        press(harness, FunctionId.SELECT, FunctionId.NEXT, FunctionId.SELECT)
        assertNotNull("ended, with the session still open", harness.rideRecorder.halted.value)

        press(harness, FunctionId.BACK)
        ride(harness, fixes(200, 10, fromMeters = 5_300.0))
        harness.disconnect()
        runCurrent()

        val loaded = harness.rideStore.settled().map { harness.rideStore.load(it.id)!! }
            .sortedBy { it.segments.first().fixes.first().timeMillis }
        assertEquals(2, loaded.size)
        val (first, second) = loaded
        assertEquals(CloseKind.RIDER_ENDED, first.segments.single().document!!.closeKind)
        assertEquals("nothing of the trailer", listOf(10, 10), first.pieces.map { it.fixes.size })
        assertEquals("nor its distance", 180.0, first.document.summary!!.distanceMeters, 5.0)
        assertEquals(1, first.segments.single().events.count { it is RideEvent.Marker && it.kind == MarkerKind.RIDER_BOOKMARK })
        assertEquals(CloseKind.SESSION_CLOSED, second.segments.single().document!!.closeKind)
        assertEquals(10, second.segments.single().fixes.size)
    }

    /** Nothing but the end of the first ride says so: no other ride was opened before the link was lost. */
    @Test
    fun aReconnectionAfterEndingIsANewRide() = runTest {
        val harness = onTheRidePage()
        ride(harness, fixes(0, 10))
        press(harness, FunctionId.SELECT, FunctionId.NEXT, FunctionId.SELECT)
        assertNotNull(harness.rideRecorder.halted.value)
        harness.disconnect()
        runCurrent()
        val ended = harness.rideStore.settled().single()

        harness.connect()
        runCurrent()
        ride(harness, fixes(20, 10, fromMeters = 100.0))
        harness.disconnect()
        runCurrent()

        val rides = harness.rideStore.settled()
        assertEquals(2, rides.size)
        assertEquals(ended, rides.single { it.id == ended.id })
    }

    /** The page keeps mute on the key for a touch of it; holding it is the rider's shortcut everywhere. */
    @Test
    fun holdingDownStillOpensTheGarage() = runTest {
        val harness = SessionHarness(backgroundScope)
        val door = GarageAction(id = "door", name = "Front door", url = "https://ha.local/door")
        harness.settings.updateSettings {
            it.copy(garage = GarageSettings(actions = listOf(door)), holdDownAction = HoldDownAction.GARAGE)
        }
        onTheRidePage(harness)

        press(harness, FunctionId.VOLUME_MUTE)
        assertEquals(listOf("RootMenu", "GarageMenu"), harness.trail())

        press(harness, FunctionId.BACK, FunctionId.SELECT)
        assertEquals(listOf("RootMenu", "RidePage"), harness.trail())
        press(harness, FunctionId.MENU)
        assertEquals(listOf("RootMenu"), harness.trail())
    }
}
