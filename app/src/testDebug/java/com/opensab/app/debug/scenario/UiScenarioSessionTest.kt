package com.opensab.app.debug.scenario

import com.opensab.app.e2e.SessionHarness
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.scan.VehicleScanUiIntent
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.defaultVehicleName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/** The scenario session has to move the way a real one does, in the same order and on the same clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class UiScenarioSessionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun TestScope.session() =
        UiScenarioSession(backgroundScope.coroutineContext).also { runCurrent() }

    private fun TestScope.record(sessions: SabSessions): List<String> {
        val seen = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sessions.state.collect { seen += it.label() }
        }
        return seen
    }

    private fun SabSessionState.label() =
        if (this is SabSessionState.Connecting) step.name else this::class.java.simpleName

    private fun TestScope.advance(session: UiScenarioSession) {
        session.advance()
        runCurrent()
    }

    private fun TestScope.start(session: UiScenarioSession) {
        session.start(SessionHarness.MAC, SessionOrigin.SCANNER)
        runCurrent()
    }

    @Test
    fun `it goes through the same states as a session against the simulated BTU`() = runTest {
        val harness = SessionHarness(backgroundScope)
        val real = record(harness.sessions)
        harness.connect().getOrThrow()
        harness.disconnect()
        runCurrent()

        val session = session()
        val scripted = record(session)
        start(session)
        while (session.state.value !is SabSessionState.Connected) advance(session)
        session.stop(SessionOrigin.DASHBOARD)
        runCurrent()

        assertTrue("The reference run has to connect: $real", "Connected" in real)
        assertEquals(real, scripted)
    }

    /** What the rider can tell apart about the motorcycle, whichever series code it reports. */
    private data class Memory(
        val step: String,
        val asksForCluster: Boolean,
        val saved: List<ClusterDisplay>,
        val connectedAs: ClusterDisplay? = null,
        val defaultName: Boolean? = null,
    )

    /** Pairs from the scan screen answering SEGMENT, disconnects, and picks the motorcycle again. */
    private fun TestScope.pairLeaveAndReturn(
        scan: VehicleScanViewModel,
        sessions: SabSessions,
        connect: () -> Unit,
        disconnect: () -> Unit,
    ): List<Memory> {
        val screen = backgroundScope.launch { scan.uiState.collect { } }
        runCurrent()
        val seen = mutableListOf<Memory>()
        fun look(step: String) {
            runCurrent()
            val ui = scan.uiState.value
            seen += Memory(step, ui.askClusterFor != null, ui.knownVehicles.map { it.clusterDisplay })
        }
        // Apart from look(): the simulated BTU connects on the pick itself, the script when told to.
        fun lookConnected(step: String) {
            look(step)
            val vehicle = (sessions.state.value as? SabSessionState.Connected)?.vehicle
            seen += seen.removeAt(seen.lastIndex).copy(
                connectedAs = vehicle?.clusterDisplay,
                defaultName = vehicle?.let { it.displayName == defaultVehicleName(it.vehicleInfo.seriesCode) },
            )
        }
        val device = PreviewMockData.sampleScannedDevices.first()

        scan.sendIntent(VehicleScanUiIntent.ConnectToDevice(device))
        look("first pick")
        scan.sendIntent(VehicleScanUiIntent.AnswerClusterDisplay(ClusterDisplay.SEGMENT))
        runCurrent()
        connect()
        lookConnected("connected")
        disconnect()
        look("disconnected")
        scan.sendIntent(VehicleScanUiIntent.ConnectToDevice(device))
        look("second pick")
        // Asked again, nothing has started: the comparison below is what has to say so.
        if (scan.uiState.value.askClusterFor == null) connect()
        lookConnected("connected again")
        screen.cancel()
        return seen
    }

    @Test
    fun `it remembers a motorcycle between connections as a session against the simulated BTU does`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.btu.boot()
        val real = pairLeaveAndReturn(
            scan = mainDispatcherRule.register(harness.scanViewModel()),
            sessions = harness.sessions,
            connect = { runCurrent() },
            disconnect = {
                harness.sessionLauncher.stop(SessionOrigin.DASHBOARD)
                runCurrent()
                harness.btu.boot()
            },
        )

        val session = session()
        val scripted = pairLeaveAndReturn(
            scan = mainDispatcherRule.register(scanViewModel(UiScenario.SCAN_TEST_DEVICE, session)),
            sessions = session,
            connect = { while (session.state.value !is SabSessionState.Connected) advance(session) },
            disconnect = { session.stop(SessionOrigin.DASHBOARD) },
        )

        assertEquals("The reference run has to reconnect: $real", ClusterDisplay.SEGMENT, real.last().connectedAs)
        assertEquals(real.joinToString("\n"), scripted.joinToString("\n"))
    }

    /** `DefaultDeviceBonder` skips a pairing the phone already has. */
    @Test
    fun `a paired motorcycle goes straight to the link the next time`() = runTest {
        val session = session()
        start(session)
        advance(session)
        session.stop(SessionOrigin.SCANNER)
        runCurrent()

        start(session)
        advance(session)

        assertEquals(ConnectionStep.NEGOTIATING_MTU, (session.state.value as SabSessionState.Connecting).step)
    }

    @Test
    fun `a pairing that failed is asked for again`() = runTest {
        val session = session()
        start(session)
        session.fail(IOException("scripted"))
        runCurrent()
        assertTrue(session.state.value is SabSessionState.Error)

        start(session)
        advance(session)
        assertTrue("only the bond has passed", session.state.value is SabSessionState.Error)
        advance(session)

        assertEquals(ConnectionStep.NEGOTIATING_MTU, (session.state.value as SabSessionState.Connecting).step)
    }

    @Test
    fun `an attempt stays where it is however long nobody advances it`() = runTest {
        val session = session()
        start(session)
        advance(session)
        advance(session)

        advanceTimeBy(600_000)
        runCurrent()

        assertEquals(ConnectionStep.NEGOTIATING_MTU, (session.state.value as SabSessionState.Connecting).step)
    }

    @Test
    fun `a failed link is retried when the real backoff expires and not a millisecond before`() = runTest {
        val session = session()
        start(session)
        advance(session)
        session.fail(IOException("scripted"))
        runCurrent()
        assertEquals(ConnectionStep.WAITING_TO_RETRY, (session.state.value as SabSessionState.Connecting).step)

        advanceTimeBy(1_999)
        runCurrent()
        assertThrows(IllegalStateException::class.java) { session.advance() }

        advanceTimeBy(1)
        runCurrent()
        repeat(2) { advance(session) }
        assertEquals(ConnectionStep.ESTABLISHING_SECURITY, (session.state.value as SabSessionState.Connecting).step)
    }

    @Test
    fun `a motorcycle that leaves during the wait ends in an error`() = runTest {
        val session = session()
        start(session)
        advance(session)
        session.fail(IOException("scripted"))
        runCurrent()

        session.linked.value = false
        runCurrent()

        assertTrue(session.state.value is SabSessionState.Error)
    }

    @Test
    fun `the failure of a scenario is the one of its controller`() = runTest {
        val session = session()
        val cause = IOException("scripted")
        start(session)
        session.fail(cause)
        runCurrent()

        val failure = checkNotNull(session.failure.value)
        assertEquals(SessionOrigin.SCANNER, failure.origin)
        assertSame(cause, failure.cause)

        session.dismissFailure(failure.attempt)
        assertNull(session.failure.value)
    }

    @Test
    fun `stopping mid-attempt disconnects and leaves nothing to advance`() = runTest {
        val session = session()
        start(session)
        advance(session)
        advance(session)

        session.stop(SessionOrigin.SCANNER)
        runCurrent()

        assertEquals(SabSessionState.Disconnected, session.state.value)
        assertThrows(IllegalStateException::class.java) { session.advance() }
    }
}
