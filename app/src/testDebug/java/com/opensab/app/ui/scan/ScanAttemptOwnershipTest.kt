package com.opensab.app.ui.scan

import com.opensab.app.debug.scenario.UiScenarioSession
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.ble.MockBleScanner
import com.opensab.sab.session.ble.ScannedDevice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/** Two motorcycles on file and the real session controller: the row is only about the attempt this screen asked for. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanAttemptOwnershipTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class Screen(val session: UiScenarioSession, val viewModel: VehicleScanViewModel) {
        val row get() = viewModel.uiState.value
        val state get() = session.state.value
    }

    /** The first one, asked for from this screen and waiting to be bonded: no stage published yet. */
    private suspend fun TestScope.asked(): Screen {
        val session = UiScenarioSession(backgroundScope.coroutineContext)
        for (mac in listOf(MINE, OTHER)) session.vehicles.saveVehicle(PreviewMockData.sampleVehicle1.copy(macAddress = mac))
        val viewModel = mainDispatcherRule.register(
            VehicleScanViewModel(MockBleScanner(), session.vehicles, session, session, emptyList(), FakePermissionStatusReader()),
        )
        viewModel.sendIntent(VehicleScanUiIntent.ConnectToDevice(ScannedDevice("mine", MINE, -60)))
        runCurrent()
        assertEquals(MINE, viewModel.uiState.value.pairingAddress)
        return Screen(session, viewModel)
    }

    private fun TestScope.advance(screen: Screen, stages: Int) = repeat(stages) {
        screen.session.advance()
        runCurrent()
    }

    private fun TestScope.otherArrives(screen: Screen) {
        screen.session.start(OTHER, SessionOrigin.RECEIVER)
        runCurrent()
    }

    private fun TestScope.cancel(screen: Screen) {
        screen.viewModel.sendIntent(VehicleScanUiIntent.CancelConnect)
        runCurrent()
    }

    private fun assertFree(screen: Screen) {
        assertNull(screen.row.pairingAddress)
        assertNull(screen.row.connectionStep)
        assertNull(screen.row.error)
    }

    @Test
    fun `an automatic start of another motorcycle frees the row of the one it replaced`() = runTest {
        val screen = asked()
        advance(screen, stages = 2)
        assertEquals(ConnectionStep.NEGOTIATING_MTU, screen.row.connectionStep)

        otherArrives(screen)

        assertFree(screen)
        advance(screen, stages = 2)
        screen.session.fail(IOException("the other one"))
        runCurrent()
        assertFree(screen)
    }

    @Test
    fun `the row is freed too when it is replaced before its first stage`() = runTest {
        val screen = asked()

        otherArrives(screen)

        assertFree(screen)
    }

    @Test
    fun `the row is freed too when it is replaced while its retry waits`() = runTest {
        val screen = asked()
        advance(screen, stages = 1)
        screen.session.fail(IOException("no link"))
        runCurrent()

        otherArrives(screen)

        assertFree(screen)
    }

    @Test
    fun `a cancel that arrives after being replaced leaves the other motorcycle alone`() = runTest {
        val screen = asked()
        advance(screen, stages = 2)
        otherArrives(screen)

        cancel(screen)

        advance(screen, stages = 2 + ConnectionStep.entries.size - 1)
        assertEquals(OTHER, (screen.state as SabSessionState.Connected).vehicle.macAddress)
    }

    @Test
    fun `cancelling before the first stage ends the attempt`() = runTest {
        val screen = asked()

        cancel(screen)

        assertFree(screen)
        assertTrue("nothing waits any more", runCatching { screen.session.advance() }.isFailure)
        assertEquals(SabSessionState.Disconnected, screen.state)
    }

    @Test
    fun `cancelling while a retry waits ends the attempt`() = runTest {
        val screen = asked()
        advance(screen, stages = 1)
        screen.session.fail(IOException("no link"))
        runCurrent()
        assertEquals(ConnectionStep.WAITING_TO_RETRY, screen.row.connectionStep)

        cancel(screen)
        assertEquals(SabSessionState.Disconnected, screen.state)

        advanceTimeBy(120_000)
        runCurrent()
        assertFree(screen)
        assertTrue("no retry was opened", runCatching { screen.session.advance() }.isFailure)
    }

    private companion object {
        const val MINE = "02:00:00:00:00:01"
        const val OTHER = "02:00:00:00:00:02"
    }
}
