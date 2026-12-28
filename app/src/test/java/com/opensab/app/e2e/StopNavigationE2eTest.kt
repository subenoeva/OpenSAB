package com.opensab.app.e2e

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

        press(harness, FunctionId.NEXT, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        assertFalse(stripIsClear(harness))
        press(harness, FunctionId.SELECT)

        assertEquals(1, presses)
        assertEquals(1, harness.timesInFront)
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)

        // What Maps does with it: its notification goes.
        harness.navigationBus.post(null)
        runCurrent()
        assertTrue(stripIsClear(harness))
        assertFalse(harness.lastPage.containsAscii("200 m"))
        press(harness, FunctionId.NEXT)
        assertFalse("the entry went too", harness.lastPage.containsAscii("Stop navigation"))
    }

    @Test
    fun `a button that Maps has cancelled changes nothing and breaks nothing`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        harness.navigationBus.post(turn, stop = exit { error("cancelled") })
        runCurrent()

        press(harness, FunctionId.NEXT, FunctionId.NEXT, FunctionId.SELECT)

        assertEquals(0, harness.timesInFront)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        assertFalse("still guiding", stripIsClear(harness))
    }

    @Test
    fun `without a button to press, or without guidance, there is no entry`() = testScope.runTest {
        val harness = connected(SessionHarness(backgroundScope))
        for (guidance in listOf(null, turn)) {
            harness.navigationBus.post(guidance)
            runCurrent()
            press(harness, FunctionId.MENU, FunctionId.NEXT, FunctionId.NEXT)
            assertFalse(harness.btu.baseFrames().any { it.payload.containsAscii("Stop navigation") })
            press(harness, FunctionId.PREVIOUS, FunctionId.PREVIOUS)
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

        press(harness, FunctionId.NEXT, FunctionId.NEXT)
        assertTrue(harness.lastPage.containsAscii("Stop navigation"))
        press(harness, FunctionId.SELECT)

        assertNull(harness.nav.currentInstruction.value)
        assertNull(harness.routeNavigator.state.value.routeName)
        assertEquals(1, harness.timesInFront)
        assertTrue(stripIsClear(harness))
    }
}
