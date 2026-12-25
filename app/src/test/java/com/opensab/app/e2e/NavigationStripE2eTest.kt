package com.opensab.app.e2e

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The turn that stays under the other pages, from the notification to the wire, on the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigationStripE2eTest {

    private fun turn(distance: String) = NavInstruction(
        title = "Turn right",
        streetName = "Gran Via",
        distanceFormatted = distance,
        maneuver = ManeuverType.TURN_RIGHT
    )

    private val SessionHarness.strips get() = btu.frames.filter { it.commandId == CommandId.POP_UP.value }

    private fun isClear(frame: WireFrame) =
        frame.payload.contentEquals(ProjectionFrame.DismissModal(frame.requestId).encode())

    @Test
    fun `it follows the rider round the pages, steps aside for navigation and SOS, and goes with the route`() = runTest {
        val harness = SessionHarness(backgroundScope, crashClockMillis = { testScheduler.currentTime })
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        assertEquals("nothing without guidance", 0, harness.strips.size)

        harness.navigationBus.post(turn("200 m"))
        runCurrent()
        val first = harness.strips.single()
        assertEquals(IconId.DA_TURN_RIGHT.id, first.payload[3].toInt() and 0xFF)
        assertTrue(first.payload.containsAscii("200 m - Gran Via"))

        // Weather, the first entry of the carousel, with the turn still moving underneath.
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        harness.navigationBus.post(turn("150 m"))
        runCurrent()
        assertEquals(2, harness.strips.size)
        assertTrue(harness.strips.last().payload.containsAscii("150 m - Gran Via"))

        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue("an SOS clears it", isClear(harness.strips.last()))
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertTrue("and it comes back after", harness.strips.last().payload.containsAscii("150 m - Gran Via"))

        // Back to the carousel and into Navigation, the second entry.
        harness.btu.press(FunctionId.MENU)
        runCurrent()
        harness.btu.press(FunctionId.NEXT)
        runCurrent()
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals("NavigationPage", harness.engine.stack.peek()?.name)
        assertTrue("the page itself shows the turn", isClear(harness.strips.last()))

        harness.btu.press(FunctionId.BACK)
        runCurrent()
        assertTrue(harness.strips.last().payload.containsAscii("150 m - Gran Via"))
        harness.navigationBus.post(null)
        runCurrent()
        assertTrue("no old turn is left behind", isClear(harness.strips.last()))
    }
}
