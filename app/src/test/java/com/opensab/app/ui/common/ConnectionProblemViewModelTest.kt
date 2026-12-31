package com.opensab.app.ui.common

import app.cash.turbine.test
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.scan.ScanError
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionFailure
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.TransportUnreachableException
import com.opensab.sab.session.ble.NotBondedException
import com.opensab.sab.session.crypto.KeyValidationException
import com.opensab.sab.session.crypto.NoStoredKeyException
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.defaultVehicleName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionProblemViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val sessions = FakeSessions()
    private val launcher = RecordingLauncher()
    private val vehicles = InMemoryVehicleRepository()

    private fun viewModel() =
        mainDispatcherRule.register(ConnectionProblemViewModel(sessions, vehicles, launcher))

    private val ConnectionProblemViewModel.problem get() = uiState.value

    private fun ConnectionProblemViewModel.retry() =
        sendIntent(ConnectionProblemIntent.RetryConnection(problem!!.attempt))

    /** Pressed, and picked up by the controller, which forgets the failure on the way. */
    private fun retrying(): ConnectionProblemViewModel {
        sessions.fail(FIRST)
        return viewModel().also {
            it.retry()
            sessions.accept()
        }
    }

    @Test
    fun `a failure of the receiver or the dashboard is a problem`() = runTest {
        val viewModel = viewModel()
        assertNull(viewModel.problem)

        for (origin in listOf(SessionOrigin.RECEIVER, SessionOrigin.DASHBOARD)) {
            sessions.fail(SessionAttemptId(origin.name), origin)

            assertEquals(ScanError.TransportUnreachable, viewModel.problem?.error)
            assertEquals(SessionAttemptId(origin.name), viewModel.problem?.attempt)
        }
    }

    @Test
    fun `one of the scanner is not`() = runTest {
        val viewModel = viewModel()

        sessions.fail(FIRST, SessionOrigin.SCANNER)

        assertNull("the scan screen already shows it", viewModel.problem)
    }

    @Test
    fun aRecoveryThatFailsIsShownWhoeverAskedForIt() = runTest {
        val viewModel = viewModel()

        sessions.fail(FIRST, SessionOrigin.SCANNER, NoStoredKeyException(), afterConnected = true)

        assertEquals(ScanError.ClusterResetRequired, viewModel.problem?.error)
    }

    @Test
    fun `a missing key offers the Bluetooth settings`() = runTest {
        val viewModel = viewModel()
        sessions.fail(FIRST, cause = NoStoredKeyException())

        assertEquals(ScanError.ClusterResetRequired, viewModel.problem?.error)
        assertEquals(ConnectionProblemAction.OpenBluetoothSettings, viewModel.problem?.action)

        viewModel.uiEvents.test {
            viewModel.sendIntent(ConnectionProblemIntent.OpenBluetoothSettings)
            assertEquals(ConnectionProblemEvent.OpenBluetoothSettings, awaitItem())
        }
    }

    @Test
    fun `anything else offers to retry`() = runTest {
        val viewModel = viewModel()
        val causes = listOf(TransportUnreachableException(MAC, null), KeyValidationException(rejected = true), IllegalStateException("x"))
        for (cause in causes) {
            sessions.fail(SessionAttemptId.next(), cause = cause)
            assertEquals(ConnectionProblemAction.Retry, viewModel.problem?.action)
        }
    }

    @Test
    fun `it is there for a screen that opens later`() = runTest {
        sessions.fail(FIRST)

        assertEquals(FIRST, viewModel().problem?.attempt)
    }

    @Test
    fun `the name is the saved one`() = runTest {
        val viewModel = viewModel()
        sessions.fail(FIRST)
        assertEquals(defaultVehicleName(""), viewModel.problem?.vehicleName)
        assertFalse("got ${viewModel.problem}", viewModel.problem.toString().contains(MAC))

        vehicles.saveVehicle(PreviewMockData.sampleVehicle1.copy(macAddress = MAC, displayName = "Forza"))
        sessions.fail(SECOND)
        assertEquals("Forza", viewModel.problem?.vehicleName)
        assertFalse("got ${viewModel.problem}", viewModel.problem.toString().contains(MAC))
    }

    @Test
    fun `retrying starts from the dashboard and shows the stage`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()

        viewModel.retry()
        assertEquals(listOf(MAC to SessionOrigin.DASHBOARD), launcher.starts)
        assertTrue(viewModel.problem!!.retrying)

        sessions.accept()
        assertTrue("the card outlives the failure it came from", viewModel.problem!!.retrying)
        assertEquals(ScanError.TransportUnreachable, viewModel.problem?.error)
        assertNull(viewModel.problem?.step)

        sessions.state.value = SabSessionState.Connecting(ConnectionStep.ARMING_CHANNELS, launcher.asked)
        assertEquals(ConnectionStep.ARMING_CHANNELS, viewModel.problem?.step)
    }

    @Test
    fun `a retry that connects, is abandoned or is disconnected takes the card away`() = runTest {
        val endings = listOf<(SessionAttemptId) -> Unit>(
            { sessions.state.value = connected(it) },
            { sessions.abandoned.tryEmit(it) },
            { sessions.state.value = SabSessionState.Disconnected },
        )
        for (end in endings) {
            val viewModel = retrying()
            assertTrue(viewModel.problem!!.retrying)

            end(launcher.asked!!)

            assertNull(viewModel.problem)
        }
    }

    @Test
    fun `a retry that fails shows the new failure`() = runTest {
        val viewModel = retrying()
        sessions.state.value = SabSessionState.Connecting(ConnectionStep.ESTABLISHING_SECURITY, launcher.asked)

        sessions.fail(launcher.asked!!, SessionOrigin.DASHBOARD, NoStoredKeyException())

        assertEquals(ScanError.ClusterResetRequired, viewModel.problem?.error)
        assertFalse(viewModel.problem!!.retrying)
        assertEquals(launcher.asked, viewModel.problem?.attempt)
    }

    @Test
    fun `a scan that takes the attempt over releases the card`() = runTest {
        val viewModel = retrying()
        sessions.state.value = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU, launcher.asked)

        sessions.state.value = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU, SECOND)
        assertNull(viewModel.problem)

        sessions.fail(SECOND, SessionOrigin.SCANNER)
        assertNull(viewModel.problem)
    }

    @Test
    fun `a retry nobody picks up goes back to the failure`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()
        val shown = viewModel.problem
        viewModel.retry()

        advanceTimeBy(9_999)
        runCurrent()
        assertTrue(viewModel.problem!!.retrying)
        advanceTimeBy(2)
        runCurrent()

        assertEquals(shown, viewModel.problem)
    }

    /** Pairing and opening the link publish no stage, and between them they can take well over 10 s. */
    @Test
    fun `a retry picked up without a stage stays until it ends`() = runTest {
        val endings = listOf<(SessionAttemptId) -> Unit>(
            { sessions.state.value = connected(it) },
            { sessions.state.value = SabSessionState.Disconnected },
            { sessions.abandoned.tryEmit(it) },
            { sessions.fail(it, SessionOrigin.DASHBOARD, NoStoredKeyException()) },
        )
        for (end in endings) {
            val viewModel = retrying()

            advanceTimeBy(40_000)
            runCurrent()
            assertTrue("still under way", viewModel.problem?.retrying == true)

            end(launcher.asked!!)
            assertFalse(viewModel.problem?.retrying ?: false)
        }
    }

    @Test
    fun `once it has been picked up a retry may take as long as it needs`() = runTest {
        val viewModel = retrying()
        sessions.state.value = SabSessionState.Connecting(ConnectionStep.RUNNING_ASSIGNMENT, launcher.asked)

        advanceTimeBy(60_000)
        runCurrent()

        assertTrue(viewModel.problem!!.retrying)
    }

    @Test
    fun `a retry that finds the motorcycle already connected ends at once`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()
        sessions.state.value = connected(SECOND)

        viewModel.retry()

        assertFalse(viewModel.problem?.retrying ?: false)
    }

    @Test
    fun `the card can be closed while it retries`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()
        viewModel.retry()

        viewModel.sendIntent(ConnectionProblemIntent.Dismiss(viewModel.problem!!.attempt))

        assertNull("not even the failure it came from", viewModel.problem)
        assertEquals("the connection goes on", emptyList<SessionOrigin>(), launcher.stops)
    }

    @Test
    fun `closing the card forgets the failure`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()

        viewModel.sendIntent(ConnectionProblemIntent.Dismiss(FIRST))

        assertNull(viewModel.problem)
        assertNull(sessions.failure.value)
    }

    @Test
    fun `an old attempt is ignored`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()
        sessions.fail(SECOND)
        val shown = viewModel.problem

        viewModel.sendIntent(ConnectionProblemIntent.RetryConnection(FIRST))
        viewModel.sendIntent(ConnectionProblemIntent.Dismiss(FIRST))

        assertEquals(shown, viewModel.problem)
        assertEquals(emptyList<Pair<String, SessionOrigin>>(), launcher.starts)
    }

    @Test
    fun `pressing retry twice asks once`() = runTest {
        sessions.fail(FIRST)
        val viewModel = viewModel()

        viewModel.sendIntent(ConnectionProblemIntent.RetryConnection(FIRST))
        viewModel.sendIntent(ConnectionProblemIntent.RetryConnection(FIRST))
        viewModel.retry()

        assertEquals(1, launcher.starts.size)
    }

    @Test
    fun pairingAgainStartsAsTheDashboard() = runTest {
        sessions.fail(FIRST, cause = NotBondedException(MAC))
        val viewModel = viewModel()
        assertEquals(ConnectionProblemAction.PairAgain, viewModel.problem?.action)

        viewModel.sendIntent(ConnectionProblemIntent.PairAgain(FIRST))
        sessions.accept()

        assertEquals(listOf(MAC to SessionOrigin.DASHBOARD), launcher.starts)
        assertEquals(true, viewModel.problem?.retrying)
        assertEquals(launcher.asked, viewModel.problem?.attempt)
    }

    @Test
    fun aPairingLostDuringARecoveryOffersToPairAgain() = runTest {
        val viewModel = viewModel()

        sessions.fail(FIRST, SessionOrigin.SCANNER, NotBondedException(MAC), afterConnected = true)

        assertEquals(ScanError.NotBonded, viewModel.problem?.error)
        assertEquals(ConnectionProblemAction.PairAgain, viewModel.problem?.action)
    }

    @Test
    fun pairingAgainFromAnOldCardDoesNothing() = runTest {
        sessions.fail(FIRST, cause = NotBondedException(MAC))
        val viewModel = viewModel()

        viewModel.sendIntent(ConnectionProblemIntent.PairAgain(SECOND))

        assertEquals(emptyList<Pair<String, SessionOrigin>>(), launcher.starts)
        assertEquals(false, viewModel.problem?.retrying)
    }

    private fun connected(attempt: SessionAttemptId) =
        SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1, attempt)

    /** Publishes in the order the controller does: the failure first and then the state. */
    private class FakeSessions : SabSessions {
        override val state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        override val abandoned = MutableSharedFlow<SessionAttemptId>(extraBufferCapacity = 1)
        override val failure = MutableStateFlow<SessionFailure?>(null)

        override fun dismissFailure(attempt: SessionAttemptId) = failure.update { shown -> shown?.takeIf { it.attempt != attempt } }

        fun fail(
            attempt: SessionAttemptId,
            origin: SessionOrigin = SessionOrigin.RECEIVER,
            cause: Throwable = TransportUnreachableException(MAC, null),
            afterConnected: Boolean = false,
        ) {
            failure.value = SessionFailure(MAC, origin, cause, attempt, afterConnected)
            state.value = SabSessionState.Error(cause, attempt)
        }

        /** What a START that opens a session does before there is any stage to tell. */
        fun accept() {
            failure.value = null
        }
    }

    private class RecordingLauncher : SessionLauncher {
        val starts = mutableListOf<Pair<String, SessionOrigin>>()
        val stops = mutableListOf<SessionOrigin>()
        var asked: SessionAttemptId? = null

        override fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?) {
            asked = attempt
            starts += macAddress to origin
        }

        override fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId?) {
            stops += origin
        }

        override fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId) = error("Nobody here recovers a link")
    }

    private companion object {
        const val MAC = "02:00:00:00:00:AB"
        val FIRST = SessionAttemptId("first")
        val SECOND = SessionAttemptId("second")
    }
}
