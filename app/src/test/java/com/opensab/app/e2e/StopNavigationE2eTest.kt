package com.opensab.app.e2e

import com.opensab.domain.audio.Cue
import com.opensab.domain.nav.GuidanceStop
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.ride.Fix
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** "Stop navigation" through the real graph, from the handlebar to the bytes that reach the cluster. */
@OptIn(ExperimentalCoroutinesApi::class)
class StopNavigationE2eTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())
    private var presses = 0

    private val turn = NavInstruction(
        "Turn right", "Gran Via", "200 m", ManeuverType.TURN_RIGHT, sourcePackage = "com.google.android.apps.maps"
    )

    private fun exit(fire: () -> Unit = { presses++ }) = GuidanceStop("com.google.android.apps.maps", fire)

    private suspend fun TestScope.connected(harness: SessionHarness): SessionHarness {
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        return harness
    }

    private suspend fun TestScope.press(harness: SessionHarness, vararg keys: FunctionId) = keys.forEach {
        harness.btu.press(it)
        runCurrent()
    }

    /** From the top of the main menu, where Navigation is the second entry. */
    private suspend fun TestScope.openNavigation(harness: SessionHarness) =
        press(harness, FunctionId.NEXT, FunctionId.SELECT)

    private val SessionHarness.lastPage get() = btu.baseFrames().last().payload

    private fun stripIsClear(harness: SessionHarness): Boolean {
        val last = harness.btu.frames.last { it.commandId == CommandId.POP_UP.value }
        return last.payload.contentEquals(ProjectionFrame.DismissModal(last.requestId).encode())
    }

    @Test
    fun `Maps is stopped with its own button, OpenSAB comes up and the strip goes with the guidance`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit())
        runCurrent()

        openNavigation(harness)
        assertTrue(harness.lastPage.containsAscii("200 m - Gran Via"))
        press(harness, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        harness.cuePlayer.reset()
        press(harness, FunctionId.SELECT)

        assertEquals(1, presses)
        assertEquals(1, harness.timesInFront)
        assertEquals(listOf(Cue.SUCCESS), harness.cuePlayer.played)
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)

        // What Maps does with it: its notification goes.
        harness.navigationBus.post(null)
        runCurrent()
        assertTrue(stripIsClear(harness))
        assertFalse(harness.lastPage.containsAscii("200 m"))
    }

    @Test
    fun `the main menu goes from Navigation to Phone, with nothing in between`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit())
        runCurrent()

        press(harness, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Navigation"))
        press(harness, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Phone"))
    }

    @Test
    fun `up and down change the view and never the volume, and select repeats the turn on the first one`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit())
        runCurrent()
        openNavigation(harness)

        for (key in listOf(FunctionId.PREVIOUS, FunctionId.NEXT)) {
            press(harness, key)
            assertTrue("$key", harness.lastPage.containsAscii("Stop navigation"))
            press(harness, key)
            assertTrue("$key", harness.lastPage.containsAscii("200 m - Gran Via"))
        }
        press(harness, FunctionId.SELECT)

        assertEquals("NavigationPage", harness.engine.stack.peek()?.name)
        assertEquals(0, presses)
        assertEquals(0, harness.volume.totalCalls)
    }

    @Test
    fun `leaving stop navigation goes to the main menu and coming back starts on the turn`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit())
        runCurrent()
        openNavigation(harness)

        press(harness, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        press(harness, FunctionId.BACK)
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)
        press(harness, FunctionId.SELECT)

        assertTrue(harness.lastPage.containsAscii("200 m - Gran Via"))
        assertEquals(0, presses)
    }

    @Test
    fun `a button that Maps has cancelled changes nothing and breaks nothing`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit { error("cancelled") })
        runCurrent()

        openNavigation(harness)
        press(harness, FunctionId.NEXT, FunctionId.SELECT)

        assertEquals(0, harness.timesInFront)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        press(harness, FunctionId.NEXT)
        assertTrue("still guiding", harness.lastPage.containsAscii("200 m - Gran Via"))
    }

    @Test
    fun `without a button to press, or without guidance, there is nothing to stop it with`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        for (guidance in listOf(null, turn)) {
            harness.navigationBus.post(guidance)
            runCurrent()
            openNavigation(harness)
            press(harness, FunctionId.NEXT, FunctionId.PREVIOUS)
            assertFalse(harness.btu.baseFrames().any { it.payload.containsAscii("Stop navigation") })
            press(harness, FunctionId.MENU, FunctionId.PREVIOUS)
        }
    }

    @Test
    fun `the GPX route is let go and does not come back`() = testScope.runTest {
        val gpx = "<gpx><trk><trkseg>" +
            (0..40).joinToString("") { "<trkpt lat=\"${42.5 + it * 0.001}\" lon=\"-8.8\"/>" } + "</trkseg></trk></gpx>"
        val harness = SessionHarness(backgroundScope)
        harness.routeNavigator.load(gpx.byteInputStream())
        connected(harness)
        harness.ridePositions.emit(Fix(0L, 42.5, -8.8, horizontalAccuracyMeters = 4.0))
        advanceTimeBy(1_000)
        runCurrent()

        openNavigation(harness)
        press(harness, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        press(harness, FunctionId.SELECT)

        assertNull(harness.nav.currentInstruction.value)
        assertNull(harness.routeNavigator.state.value.routeName)
        assertEquals(1, harness.timesInFront)
        assertTrue(stripIsClear(harness))
    }
}
