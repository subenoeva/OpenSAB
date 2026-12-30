package com.opensab.app.e2e

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.ble.BleConnectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the cluster is left with at the end of a session, on the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class FarewellE2eTest {

    private val turn = NavInstruction(
        title = "Turn right",
        streetName = "Gran Via",
        distanceFormatted = "200 m",
        maneuver = ManeuverType.TURN_RIGHT
    )

    private val SessionHarness.bandFrames get() = btu.frames.count { it.commandId == CommandId.POP_UP.value }

    private suspend fun TestScope.connected(inSab: Boolean = true): SessionHarness {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        if (inSab) harness.handOverScreen()
        runCurrent()
        return harness
    }

    @Test
    fun `disconnecting in SAB leaves the farewell on the cluster`() = runTest {
        val harness = connected()
        harness.navigationBus.post(turn)
        runCurrent()
        val before = harness.btu.frames.size

        harness.disconnect()
        runCurrent()

        val farewell = harness.btu.frames.drop(before)
        assertEquals(listOf(0x03, 0x02, 0x01), farewell.map { it.commandId })
        val (indicators, band, page) = farewell
        assertArrayEquals(ProjectionFrame.ActiveIndicators(indicators.requestId, 0).encode(), indicators.payload)
        assertArrayEquals(ProjectionFrame.DismissModal(band.requestId).encode(), band.payload)
        assertTrue(page.payload.containsAscii("OpenSAB") && page.payload.containsAscii("OFF"))
        assertEquals(BleConnectionState.Disconnected, harness.btu.transport.connectionState.value)
    }

    @Test
    fun `in HU it does not touch the screen`() = runTest {
        val harness = connected(inSab = false)
        val before = harness.btu.frames.size

        harness.disconnect()
        runCurrent()

        assertEquals(listOf(0x03, 0x02), harness.btu.frames.drop(before).map { it.commandId })
    }

    @Test
    fun `a lost link writes nothing`() = runTest {
        val harness = connected()
        val before = harness.btu.frames.size

        harness.btu.transport.disconnect()
        runCurrent()

        assertEquals(before, harness.btu.frames.size)
    }

    @Test
    fun `reconnecting does not clear a band the farewell already cleared`() = runTest {
        val harness = connected()
        harness.navigationBus.post(turn)
        runCurrent()
        assertEquals(1, harness.bandFrames)
        harness.disconnect()
        runCurrent()
        assertEquals("the farewell cleared it", 2, harness.bandFrames)
        harness.navigationBus.post(null)
        runCurrent()

        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        assertEquals(2, harness.bandFrames)
    }
}
