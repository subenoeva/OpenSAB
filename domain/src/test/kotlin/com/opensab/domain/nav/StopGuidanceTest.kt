package com.opensab.domain.nav

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StopGuidanceTest {

    private class OwnRoute(shown: NavInstruction?) : OwnRouteGuidance {
        override val instruction = MutableStateFlow(shown)
        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit
        override suspend fun clear() {
            instruction.value = null
        }
    }

    private val bus = NavigationNotificationBus()
    private var presses = 0

    private fun instruction(from: String?) = NavInstruction(
        "Turn", "Street", "90 m", ManeuverType.TURN_LEFT, timestamp = 0, fromOwnRoute = from == null, sourcePackage = from
    )

    private fun stopOf(app: String, fire: () -> Unit = { presses++ }) = GuidanceStop(app, fire)

    private fun TestScope.started(route: OwnRouteGuidance = OwnRouteGuidance.None) =
        DefaultNavigationManager(bus, route) { testScheduler.currentTime }.also {
            it.start(backgroundScope)
            runCurrent()
        }

    @Test
    fun `an app with a stop button is stopped with it`() = runTest {
        val manager = started()
        assertFalse(manager.canStopGuidance.value)

        bus.post(instruction("maps"), stop = stopOf("maps"))
        runCurrent()
        assertTrue(manager.canStopGuidance.value)
        assertTrue(manager.stopGuidance())
        assertEquals(1, presses)
        assertEquals("only the app says when it is over", "maps", manager.currentInstruction.value?.sourcePackage)

        bus.post(null)
        runCurrent()
        assertFalse(manager.canStopGuidance.value)
        assertFalse(manager.stopGuidance())
        assertEquals(1, presses)
    }

    @Test
    fun `an app without a stop button cannot be stopped`() = runTest {
        val manager = started()
        bus.post(instruction("calimoto"))
        runCurrent()

        assertFalse(manager.canStopGuidance.value)
        assertFalse(manager.stopGuidance())
    }

    @Test
    fun `a button that no longer works is a failure and not a crash`() = runTest {
        val manager = started()
        bus.post(instruction("maps"), stop = stopOf("maps") { error("cancelled") })
        runCurrent()

        assertFalse(manager.stopGuidance())
    }

    @Test
    fun `the route of OpenSAB is let go`() = runTest {
        val manager = started(OwnRoute(instruction(null)))
        assertTrue(manager.canStopGuidance.value)

        assertTrue(manager.stopGuidance())
        runCurrent()

        assertNull(manager.currentInstruction.value)
        assertFalse(manager.canStopGuidance.value)
    }

    /** One press ends what is on the cluster, never the route waiting behind it. */
    @Test
    fun `with an app guiding over the route only the app is stopped`() = runTest {
        val route = OwnRoute(instruction(null))
        val manager = started(route)
        bus.post(instruction("maps"), stop = stopOf("maps"))
        runCurrent()

        manager.stopGuidance()
        runCurrent()
        assertEquals(1, presses)
        assertTrue(route.instruction.value != null)

        bus.post(null)
        runCurrent()
        assertTrue(manager.currentInstruction.value!!.fromOwnRoute)
        assertTrue(manager.canStopGuidance.value)
    }

    @Test
    fun `nothing can be stopped once the session is over`() = runTest {
        val manager = started()
        bus.post(instruction("maps"), stop = stopOf("maps"))
        runCurrent()
        manager.stop()

        assertFalse(manager.canStopGuidance.value)
        assertFalse(manager.stopGuidance())
    }
}
