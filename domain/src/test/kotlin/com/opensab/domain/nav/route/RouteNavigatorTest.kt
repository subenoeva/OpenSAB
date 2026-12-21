package com.opensab.domain.nav.route

import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavRelaunchPolicy
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RidePositionSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class RouteNavigatorTest {

    private object Words : RouteTextResolver {
        override val locale: Locale = Locale.forLanguageTag("es")
        override fun resolve(word: RouteWord) = word.name
    }

    private class MemoryStore(var stored: GpxRoute? = null) : RouteStore {
        override fun save(input: InputStream) = GpxRouteReader.read(input).also { if (it is GpxReadResult.Success) stored = it.route }
        override fun load() = stored
        override fun clear() { stored = null }
    }

    private val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 64)
    private var requests = 0
    private val positions = RidePositionSource { requests++; fixes }
    private val granted = MutableStateFlow(true)
    private val gnss = MutableStateFlow(true)
    private val line = track(dense(M(0, 0), M(2000, 0)))
    private val store = MemoryStore(line)

    private fun TestScope.navigator() = RouteNavigator(
        store, positions, granted, gnss, RouteInstructionWriter(Words), StandardTestDispatcher(testScheduler),
    )

    private var time = 0L

    private fun TestScope.fixAt(north: Int) {
        val position = M(north, 0).position
        time += 60_000
        fixes.tryEmit(Fix(time, position.latitude, position.longitude, horizontalAccuracyMeters = 5.0))
        runCurrent()
    }

    @Test
    fun `without a route nothing is shown and no fix is asked for`() = runTest {
        store.stored = null
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        assertNull(navigator.instruction.value)
        assertEquals(RoutePhase.NONE, navigator.state.value.phase)
        assertEquals(0, requests)
    }

    @Test
    fun `a stored route is followed with distance and bearing and no maneuver`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        assertEquals("SEARCHING_GPS", navigator.instruction.value?.title)
        fixAt(500)
        fixAt(0)
        fixAt(700)
        val shown = navigator.instruction.value!!
        assertEquals("1,3 km", shown.distanceFormatted)
        assertEquals("NORTH - ROUTE_END", shown.streetName)
        assertEquals(ManeuverType.UNKNOWN, shown.maneuver)
        assertEquals(RoutePhase.FOLLOWING, navigator.state.value.phase)
    }

    @Test
    fun `without the permission or the receiver it says why and starts when they come`() = runTest {
        granted.value = false
        gnss.value = false
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        assertEquals(RoutePhase.LOCATION_NEEDS_APP, navigator.state.value.phase)
        granted.value = true
        runCurrent()
        assertEquals(RoutePhase.GNSS_OFF, navigator.state.value.phase)
        assertNull(navigator.instruction.value)
        assertEquals(0, requests)
        gnss.value = true
        runCurrent()
        assertEquals(RoutePhase.SEARCHING_GPS, navigator.state.value.phase)
        assertEquals(1, requests)
    }

    @Test
    fun `an old distance does not stay up when the fixes stop`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        fixAt(0)
        advanceTimeBy(RouteNavigator.SIGNAL_LOST_MILLIS + 1)
        assertEquals("SEARCHING_GPS", navigator.instruction.value?.title)
        fixAt(100)
        assertEquals(RoutePhase.FOLLOWING, navigator.state.value.phase)
    }

    @Test
    fun `the end is shown for a while and the route is forgotten`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        listOf(0, 1000, 2000).forEach { fixAt(it) }
        assertEquals(ManeuverType.DESTINATION, navigator.instruction.value?.maneuver)
        assertEquals("FINISHED", navigator.instruction.value?.title)
        advanceTimeBy(RouteNavigator.FINISHED_MILLIS + 1)
        runCurrent()
        assertNull(navigator.instruction.value)
        assertEquals(RoutePhase.NONE, navigator.state.value.phase)
        assertNull(store.stored)
        assertEquals(0, fixes.subscriptionCount.value)
    }

    @Test
    fun `progress outlives the session`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        fixAt(0)
        fixAt(1500)
        navigator.stop()
        runCurrent()
        assertNull(navigator.instruction.value)
        assertEquals(RoutePhase.WAITING_FOR_BIKE, navigator.state.value.phase)
        assertEquals(0, fixes.subscriptionCount.value)
        navigator.start(backgroundScope)
        runCurrent()
        fixAt(1510)
        assertEquals(RouteStatus.ON_ROUTE, navigator.state.value.guidance?.status)
    }

    @Test
    fun `a bad file keeps the current route, and clearing removes it`() = runTest {
        val navigator = navigator()
        navigator.restore()
        assertEquals(RoutePhase.WAITING_FOR_BIKE, navigator.state.value.phase)
        assertEquals(GpxReadResult.Failure(GpxProblem.NOT_GPX), navigator.load("junk".byteInputStream()))
        assertEquals("Test", navigator.state.value.routeName)
        val result = navigator.load("<gpx><metadata><name>New</name></metadata><wpt lat=\"1\" lon=\"1\"/></gpx>".byteInputStream())
        assertTrue(result is GpxReadResult.Success)
        assertEquals("New", navigator.state.value.routeName)
        navigator.clear()
        assertEquals(RoutePhase.NONE, navigator.state.value.phase)
        assertNull(store.stored)
    }

    @Test
    fun `a navigation app that guides wins, and the route comes back after it`() = runTest {
        val bus = NavigationNotificationBus()
        val manager = DefaultNavigationManager(bus, navigator())
        manager.start(backgroundScope)
        runCurrent()
        fixAt(0)
        assertTrue(manager.currentInstruction.value!!.fromOwnRoute)

        val maps = NavInstruction("Turn", "Street", "90 m", ManeuverType.TURN_LEFT)
        bus.post(maps)
        runCurrent()
        assertEquals(maps, manager.currentInstruction.value)
        fixAt(500)
        assertEquals(maps, manager.currentInstruction.value)

        bus.post(null)
        runCurrent()
        assertTrue(manager.currentInstruction.value!!.fromOwnRoute)
        manager.stop()
        runCurrent()
        assertNull(manager.currentInstruction.value)
    }

    @Test
    fun `the own route is not taken for the guidance a launched app starts`() {
        val own = RouteInstructionWriter(Words).searching()
        assertFalse(NavRelaunchPolicy(baseline = null).startsGuidance(own))
    }

    @Test
    fun `distances and statuses are written short`() {
        val writer = RouteInstructionWriter(Words)
        fun shown(meters: Double, status: RouteStatus = RouteStatus.ON_ROUTE, bearing: Double = 0.0, name: String? = null) =
            writer.write(RouteGuidance(status, meters, bearing, name)).let { it.distanceFormatted to it.streetName }
        assertEquals("120 m" to "NORTH", shown(123.0, bearing = 359.0))
        assertEquals("450 m" to "SOUTHWEST - Fuel", shown(440.0, bearing = 225.0, name = "Fuel"))
        assertEquals("1,0 km" to "OFF_ROUTE - EAST", shown(990.0, RouteStatus.OFF_ROUTE, 90.0))
        assertEquals("12 km" to "WRONG_WAY - WEST", shown(12_300.0, RouteStatus.WRONG_WAY, 270.0))
        assertEquals("10 km" to "NORTH - ROUTE_START", shown(9_960.0, RouteStatus.APPROACHING))
        val guidance = RouteGuidance(RouteStatus.ON_ROUTE, 121.0, 1.0)
        assertEquals(writer.write(guidance), writer.write(guidance.copy(distanceMeters = 119.0)))
    }
}
