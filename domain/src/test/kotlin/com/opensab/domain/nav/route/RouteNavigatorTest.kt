package com.opensab.domain.nav.route

import app.cash.turbine.test
import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavRelaunchPolicy
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RidePositionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalCoroutinesApi::class)
class RouteNavigatorTest {

    private class MemoryStore(var stored: GpxRoute? = null) : RouteStore {
        override fun save(input: InputStream) = GpxRouteReader.read(input).also { if (it is GpxReadResult.Success) stored = it.route }
        override fun load() = stored
        override fun clear() { stored = null }
    }

    private val searching = RouteHeadline.Word(RouteWord.SEARCHING_GPS)
    private val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 64)
    private var requests = 0
    private val positions = RidePositionSource { requests++; fixes }
    private val granted = MutableStateFlow(true)
    private val gnss = MutableStateFlow(true)
    private val line = track(dense(M(0, 0), M(2000, 0)))
    private val store = MemoryStore(line)

    private fun TestScope.navigator() = RouteNavigator(
        store, positions, granted, gnss, StandardTestDispatcher(testScheduler),
    )

    private var time = 0L

    private fun TestScope.fixAt(north: Int, after: Long = 60_000) {
        val position = M(north, 0).position
        time += after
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
        assertEquals(searching, navigator.instruction.value?.route?.headline)
        fixAt(500)
        fixAt(0)
        fixAt(700)
        val shown = navigator.instruction.value!!
        assertEquals(RouteHeadline.Distance(RouteDistance.of(1_300.0)), shown.route?.headline)
        assertEquals(listOf(RoutePart.Word(RouteWord.NORTH), RoutePart.Word(RouteWord.ROUTE_END)), shown.route?.detail)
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
        assertEquals(searching, navigator.instruction.value?.route?.headline)
        fixAt(100)
        assertEquals(RoutePhase.FOLLOWING, navigator.state.value.phase)
    }

    @Test
    fun `it guides with a poor precision, and searches only without a usable one`() = runTest {
        for (kind in RouteKind.entries) for (speed in listOf(0.8, null)) for ((accuracy, guides) in listOf(26.0 to true, 50.0 to true, 51.0 to false)) {
            store.stored = GpxRoute(null, kind, listOf(M(0, 0), M(300, 0)).map { RoutePoint(it.position) })
            val navigator = navigator()
            navigator.start(backgroundScope)
            runCurrent()
            for (second in 0..312) {
                val at = M(second * 0.8, 0.0).position
                time += 1_000
                fixes.tryEmit(Fix(time, at.latitude, at.longitude, speedMps = speed, horizontalAccuracyMeters = accuracy))
                advanceTimeBy(1_000)
                val case = "$kind, speed $speed, accuracy $accuracy, second $second"
                assertEquals(case, if (guides) RoutePhase.FOLLOWING else RoutePhase.SEARCHING_GPS, navigator.state.value.phase)
            }
            if (guides) assertEquals(RouteHeadline.Distance(RouteDistance.of(50.0)), navigator.instruction.value?.route?.headline)
            navigator.stop()
            runCurrent()
        }
    }

    @Test
    fun `arriving closes nothing, and the guidance comes back on riding away`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        ((0..2000 step 100) + listOf(2000, 2000)).forEach { fixAt(it, after = 5_000) }
        assertEquals(ManeuverType.DESTINATION, navigator.instruction.value?.maneuver)
        assertEquals(RouteHeadline.Word(RouteWord.ARRIVED), navigator.instruction.value?.route?.headline)
        repeat(600) { fixAt(2000, after = 1_000) }
        assertEquals(RouteHeadline.Word(RouteWord.ARRIVED), navigator.instruction.value?.route?.headline)
        assertEquals(RoutePhase.FOLLOWING, navigator.state.value.phase)
        fixAt(2100, after = 5_000)
        assertEquals(RouteHeadline.Distance(RouteDistance.of(100.0)), navigator.instruction.value?.route?.headline)
        assertEquals(ManeuverType.UNKNOWN, navigator.instruction.value?.maneuver)
        assertEquals(line, store.stored)

        // The end of the session takes it off the cluster, not from the phone.
        navigator.stop()
        assertNull(navigator.instruction.value)
        assertEquals(RoutePhase.WAITING_FOR_BIKE, navigator.state.value.phase)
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

    /** Stops the route on the cluster and closes the session before anything else gets to run. */
    private fun TestScope.stopAndClose(manager: DefaultNavigationManager, beforeStop: () -> Unit = {}) {
        val session = CoroutineScope(backgroundScope.coroutineContext + Job())
        manager.start(session)
        runCurrent()
        assertTrue(manager.currentInstruction.value!!.fromOwnRoute)

        beforeStop()
        assertTrue(manager.stopGuidance())
        manager.stop()
        session.cancel()
    }

    @Test
    fun `a route stopped just before the session closes does not come back`() = runTest {
        val manager = DefaultNavigationManager(NavigationNotificationBus(), navigator())
        stopAndClose(manager)

        // The motorcycle is back before the file is gone.
        manager.start(backgroundScope)
        runCurrent()
        assertNull("stored", store.stored)
        assertNull("next session", manager.currentInstruction.value)

        val nextProcess = navigator()
        nextProcess.restore()
        assertEquals(RoutePhase.NONE, nextProcess.state.value.phase)
    }

    @Test
    fun `a stop that has to wait for the store survives the close too`() = runTest {
        val navigator = navigator()
        val manager = DefaultNavigationManager(NavigationNotificationBus(), navigator)
        stopAndClose(manager) {
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { navigator.load("junk".byteInputStream()) }
        }
        runCurrent()

        assertNull("stored", store.stored)
        manager.start(backgroundScope)
        runCurrent()
        assertNull("next session", manager.currentInstruction.value)
    }

    private class ShownRoute(shown: NavInstruction) : OwnRouteGuidance {
        override val instruction = MutableStateFlow<NavInstruction?>(shown)
        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit
        override suspend fun clear() = Unit
    }

    private val own = OwnRoute.searching()

    private fun TestScope.manager(bus: NavigationNotificationBus, route: OwnRouteGuidance = ShownRoute(own)) =
        DefaultNavigationManager(bus, route) { testScheduler.currentTime }

    private fun maps(at: Long) = NavInstruction("Turn", "Street", "90 m", ManeuverType.TURN_LEFT, timestamp = at)

    @Test
    fun `an app that was guiding before the motorcycle connected wins too`() = runTest {
        val bus = NavigationNotificationBus()
        bus.post(maps(at = 0))
        advanceTimeBy(60_000)
        val manager = manager(bus)
        manager.start(backgroundScope)
        runCurrent()
        assertEquals(maps(at = 0), manager.currentInstruction.value)

        manager.stop()
        bus.post(null)
        manager.start(backgroundScope)
        runCurrent()
        assertEquals("guidance over before connecting does not come back", own, manager.currentInstruction.value)
    }

    @Test
    fun `an app that goes silent gives way to the route, and takes over when it speaks again`() = runTest {
        val bus = NavigationNotificationBus()
        val manager = manager(bus)
        manager.start(backgroundScope)
        runCurrent()
        bus.post(maps(at = 0))
        advanceTimeBy(DefaultNavigationManager.APP_SILENT_MILLIS - 1)
        assertEquals(maps(at = 0), manager.currentInstruction.value)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(own, manager.currentInstruction.value)
        val later = maps(at = testScheduler.currentTime)
        bus.post(later)
        runCurrent()
        assertEquals(later, manager.currentInstruction.value)
    }

    @Test
    fun `an expired notification found on connecting is not guidance`() = runTest {
        val bus = NavigationNotificationBus()
        bus.post(maps(at = 0))
        advanceTimeBy(DefaultNavigationManager.APP_SILENT_MILLIS + 1)
        for ((route, expected) in listOf(ShownRoute(own) to own, OwnRouteGuidance.None to null)) {
            val manager = manager(bus, route)
            manager.start(backgroundScope)
            runCurrent()
            assertEquals(expected, manager.currentInstruction.value)
            manager.stop()
        }
    }

    @Test
    fun `with no route the last maneuver of a silent app stays`() = runTest {
        val bus = NavigationNotificationBus()
        val manager = manager(bus, OwnRouteGuidance.None)
        manager.start(backgroundScope)
        runCurrent()
        bus.post(maps(at = 0))
        advanceTimeBy(2 * DefaultNavigationManager.APP_SILENT_MILLIS)
        assertEquals(maps(at = 0), manager.currentInstruction.value)
    }

    @Test
    fun `the own route is not taken for the guidance a launched app starts`() {
        val own = OwnRoute.searching()
        assertFalse(NavRelaunchPolicy(baseline = null).startsGuidance(own))
    }

    /** Or the cluster would be drawn again on every fix. */
    @Test
    fun `two positions that read the same publish one instruction`() = runTest {
        val navigator = navigator()
        navigator.instruction.test {
            assertNull(awaitItem())
            navigator.start(backgroundScope)
            assertEquals(OwnRoute.searching(), awaitItem())
            fixAt(0)
            assertEquals(RouteHeadline.Distance(RouteDistance.of(2_000.0)), awaitItem()?.route?.headline)
            fixAt(10)
            expectNoEvents()
        }
    }

    /** What is stored has no language, so none can get old. */
    @Test
    fun `nothing it publishes has words in it`() = runTest {
        val navigator = navigator()
        navigator.start(backgroundScope)
        runCurrent()
        fun words() = navigator.instruction.value!!.let { it.title + it.streetName + it.distanceFormatted }
        assertEquals("searching", "", words())
        for (north in (0..2000 step 100) + listOf(2000, 2000)) {
            fixAt(north, after = 5_000)
            assertEquals("at $north", "", words())
        }
        assertEquals(ManeuverType.DESTINATION, navigator.instruction.value?.maneuver)
    }
}
