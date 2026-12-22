package com.opensab.app.debug.scenario

import com.opensab.app.e2e.SessionHarness
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionOrigin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    @Test
    fun `an attempt stays where it is however long nobody advances it`() = runTest {
        val session = session()
        start(session)
        advance(session)
        advance(session)

        advanceTimeBy(600_000)
        runCurrent()

        assertEquals(SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU), session.state.value)
    }

    @Test
    fun `a failed link is retried when the real backoff expires and not a millisecond before`() = runTest {
        val session = session()
        start(session)
        advance(session)
        session.fail(IOException("scripted"))
        runCurrent()
        assertEquals(SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY), session.state.value)

        advanceTimeBy(1_999)
        runCurrent()
        assertThrows(IllegalStateException::class.java) { session.advance() }

        advanceTimeBy(1)
        runCurrent()
        repeat(3) { advance(session) }
        assertEquals(SabSessionState.Connecting(ConnectionStep.ESTABLISHING_SECURITY), session.state.value)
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
