package com.opensab.app.ui.riding

import app.cash.turbine.test
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.PopUpPriority
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RidingModeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val session = MutableStateFlow<SabSessionState>(
        SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)
    )
    private val mirror = ProjectionMirror()
    private val input = FakeInputDispatcher()
    private var handovers = 0
    private val sms = MockSmsSender()
    private lateinit var crash: CrashAlertController

    /** What the motorcycle answers when it is asked for its screen, if it does. */
    private var handoverAnswer: suspend () -> Result<Unit> = { Result.success(Unit) }

    private val viewModel by lazy {
        mainDispatcherRule.register(
            RidingModeViewModel(
                sabSessions = object : SabSessions {
                    override val state = session
                },
                projectionMirror = mirror,
                inputDispatcher = input,
                crashAlertController = crash,
                handoverCoordinator = object : ClusterHandoverCoordinator {
                    override suspend fun requestClusterHandover(): Result<Unit> {
                        handovers++
                        return handoverAnswer()
                    }
                }
            )
        )
    }

    private fun TestScope.observe() {
        crash = CrashAlertController(
            alertScope = backgroundScope,
            // A result that is certain, unlike the plain send of the double: only a failure is retried.
            smsSender = object : SmsSender by sms {
                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit
                ): SmsSendResult = when {
                    tryCommit() && sms.send(recipientNumber, text) -> SmsSendResult.SENT
                    else -> SmsSendResult.FAILED
                }
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 15)
            }
        )
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
        runCurrent()
    }

    private val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
    private val items = MirrorContent.Items(List(3) { MirrorItem("Entry $it", accent = ColorId.BLUE) }, 0)

    private fun mount(
        vararg actions: MirrorAction,
        trail: List<String> = listOf("RootMenu", "Page"),
        content: MirrorContent = MirrorContent.Lines
    ) = mirror.publishPage(MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, actions.toList(), content), trail)

    @Test
    fun `the stage follows the session and the mirror`() = runTest {
        observe()
        mirror.publishClusterOwnsScreen()
        assertEquals(RidingStage.DashKeepsScreen(overdue = false), viewModel.uiState.value.stage)

        mount()
        assertTrue(viewModel.uiState.value.stage is RidingStage.Live)

        session.value = SabSessionState.Disconnected
        assertEquals(RidingStage.Disconnected, viewModel.uiState.value.stage)
    }

    @Test
    fun `presses and selections go through the same dispatcher as the handlebar`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val token = mount(open, content = items)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = token, pressedAt = 7L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), input.injectedPresses)
        assertEquals(listOf(2), input.injectedSelections)
    }

    /** The intent queues behind whatever this ViewModel is doing, and the finger does not wait. */
    @Test
    fun `an order is dated by the finger and not by its delivery`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
        val token = mount(open, back, content = items)

        input.events.test {
            viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
            assertEquals(7L, (awaitItem() as HandlebarEvent.ButtonPressed).pressedAt)
            viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = token, pressedAt = 8L))
            assertEquals(8L, (awaitItem() as HandlebarEvent.ItemSelected).pressedAt)
            viewModel.sendIntent(RidingModeUiIntent.Back(pressedAt = 9L))
            assertEquals(9L, (awaitItem() as HandlebarEvent.ButtonPressed).pressedAt)
        }
    }

    @Test
    fun `an order made on a frame already replaced is dropped`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val old = mount(open, content = items)
        mount(open, content = items)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, old, pressedAt = 7L))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = old, pressedAt = 7L))
        runCurrent()

        assertNothingReachedTheMotorcycle()
    }

    @Test
    fun `an order under a notice, out of range or on a disabled action is dropped`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val token = mount(open.copy(enabled = false), content = items)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 3, renderToken = token, pressedAt = 7L))
        mirror.publishPopUp(MirrorPopUp("p", "Hi", PopUpPriority.SYSTEM_NOTIFICATION, emptyList()))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = token, pressedAt = 7L))
        runCurrent()

        assertNothingReachedTheMotorcycle()
    }

    @Test
    fun `an order for a session that is gone is dropped`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val token = mount(open)
        session.value = SabSessionState.Disconnected

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        runCurrent()

        assertNothingReachedTheMotorcycle()
    }

    @Test
    fun `an ordinary press never opens the garage nor cancels an alert`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        crash.startCountdown()

        for (purpose in listOf(MirrorPurpose.TriggerGarage("a"), MirrorPurpose.CancelCrash)) {
            viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, mount(open.copy(purpose = purpose)), pressedAt = 7L))
        }
        runCurrent()

        assertNothingReachedTheMotorcycle()
        assertTrue(crash.state.value is CrashAlertState.Countdown)
    }

    /** Cancelling names the alert that was drawn. A press does not, so it cancels nothing. */
    @Test
    fun `a press on the page of an alert neither cancels it nor reaches the motorcycle`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        crash.startCountdown()
        val token = mirror.publishPage(CrashCountdownPageProvider(crash).mirror(), emptyList())

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        runCurrent()

        assertNothingReachedTheMotorcycle()
        assertTrue(crash.state.value is CrashAlertState.Countdown)
    }

    @Test
    fun `an order from before the mirror was cleared is dropped`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val token = mount(open)
        mirror.clear()
        mount(open)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        runCurrent()

        assertNothingReachedTheMotorcycle()
    }

    /** The cluster has not granted its screen: the press arrived too late, which is no reason to crash. */
    @Test
    fun `a refused press leaves the screen standing`() = runTest {
        observe()
        val token = mount(open)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), input.injectedPresses)
        assertTrue(viewModel.uiState.value.stage is RidingStage.Live)
    }

    @Test
    fun `back on an alert presses nothing, closes nothing and cancels nothing`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        crash.startCountdown()
        mount(open.copy(token = MirrorActionToken.DISMISS, purpose = MirrorPurpose.CancelCrash))

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Back(pressedAt = 7L))
            runCurrent()
            expectNoEvents()
        }

        assertNothingReachedTheMotorcycle()
        assertTrue(crash.state.value is CrashAlertState.Countdown)
    }

    /** The alert outlives the session, and with it the screen that hides everything else. */
    @Test
    fun `back does nothing on an alert that goes on without the motorcycle`() = runTest {
        observe()
        crash.startCountdown()
        session.value = SabSessionState.Disconnected

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Back(pressedAt = 7L))
            runCurrent()
            expectNoEvents()
        }

        assertTrue(crash.state.value is CrashAlertState.Countdown)
    }

    @Test
    fun `cancelling waits neither for the link nor for a handover nobody answers`() = runTest {
        observe()
        handoverAnswer = { awaitCancellation() }
        viewModel.sendIntent(RidingModeUiIntent.RequestHandover)
        runCurrent()
        crash.startCountdown()
        session.value = SabSessionState.Disconnected
        runCurrent()

        viewModel.sendIntent(RidingModeUiIntent.CancelAlert(shownRun()))
        finishTheCountdown()

        assertEquals(1, handovers)
        assertEquals(0, sms.sendCount)
        assertNothingReachedTheMotorcycle()
    }

    /** The rider meant to end the test, and a real crash took its place meanwhile. */
    @Test
    fun `cancelling a test does not cancel the real alert that replaced it`() = runTest {
        observe()
        crash.startCountdown(isSimulation = true)
        runCurrent()
        val drawn = shownRun()
        crash.startCountdown()

        viewModel.sendIntent(RidingModeUiIntent.CancelAlert(drawn))
        finishTheCountdown()

        assertEquals(1, sms.sendCount)
    }

    /** Both are real and read the same, so only their identity tells them apart. */
    @Test
    fun `cancelling an alert does not cancel the next one`() = runTest {
        observe()
        crash.startCountdown()
        runCurrent()
        val drawn = shownRun()
        crash.cancelIfCurrent(drawn)
        crash.startCountdown()

        viewModel.sendIntent(RidingModeUiIntent.CancelAlert(drawn))
        finishTheCountdown()

        assertEquals(1, sms.sendCount)
    }

    @Test
    fun `the retries of an SMS that did not leave can be cancelled`() = runTest {
        observe()
        sms.nextResult = false
        crash.startCountdown()
        finishTheCountdown()
        assertEquals(CrashAlertState.SosRetryPending, viewModel.uiState.value.alert.state)

        viewModel.sendIntent(RidingModeUiIntent.CancelAlert(shownRun()))
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(1, sms.sendCount)
        assertEquals(AlertSnapshot.NONE, viewModel.uiState.value.alert)
    }

    private fun shownRun(): AlertRunId = viewModel.uiState.value.alert.runId!!

    private fun TestScope.finishTheCountdown() {
        advanceTimeBy(15_001)
        runCurrent()
    }

    private fun assertNothingReachedTheMotorcycle() {
        assertEquals(emptyList<FunctionId>(), input.injectedPresses)
        assertEquals(emptyList<Int>(), input.injectedSelections)
    }

    @Test
    fun `back on a page presses back on the motorcycle and stays`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        mount(MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT))

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Back(pressedAt = 7L))
            runCurrent()

            expectNoEvents()
            assertEquals(listOf(FunctionId.BACK), input.injectedPresses)
        }
    }

    @Test
    fun `back at the root closes the screen and presses nothing`() = runTest {
        observe()
        mount(trail = listOf("RootMenu"))

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Back(pressedAt = 7L))

            assertEquals(RidingModeUiEvent.Close, awaitItem())
            assertEquals(emptyList<FunctionId>(), input.injectedPresses)
        }
    }

    @Test
    fun `the close button leaves the motorcycle where it was`() = runTest {
        observe()
        mount(MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT))

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Close)

            assertEquals(RidingModeUiEvent.Close, awaitItem())
            assertEquals(emptyList<FunctionId>(), input.injectedPresses)
        }
    }

    @Test
    fun `the screen is asked for only when the rider asks`() = runTest {
        observe()
        mirror.publishClusterOwnsScreen()
        assertEquals(0, handovers)

        viewModel.sendIntent(RidingModeUiIntent.RequestHandover)
        runCurrent()

        assertEquals(1, handovers)
    }
}
