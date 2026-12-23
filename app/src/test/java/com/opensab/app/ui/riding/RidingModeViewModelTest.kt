package com.opensab.app.ui.riding

import app.cash.turbine.test
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.garage.garageTouch
import com.opensab.app.ui.garage.GarageOutcome
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.PopUpPriority
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
    private lateinit var crash: CrashAlertController

    private val door = GarageAction("door", "Door", "https://ha.local/door")
    private val actions = MutableStateFlow(listOf(door))
    private val opened = mutableListOf<GarageAction>()
    private val garage = garageGate(webhookClient = { action, _ ->
        opened += action
        GarageTriggerResult.Success(200)
    })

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
                },
                garage = garageTouch(garage, actions, crash.state)
            )
        )
    }

    private fun TestScope.observe() {
        crash = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = MockSmsSender(),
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
    private val items = MirrorContent.Items(List(3) { MirrorItem("Entry $it", accent = ColorId.BLUE, subject = it) }, 0)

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
        val token = mount(open, content = items)

        input.events.test {
            viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, token, pressedAt = 7L))
            assertEquals(7L, (awaitItem() as HandlebarEvent.ButtonPressed).pressedAt)
            viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = token, pressedAt = 8L))
            assertEquals(8L, (awaitItem() as HandlebarEvent.ItemSelected).pressedAt)
        }
    }

    /** The engine tells whether it is still about the same thing. Here it only has to get there. */
    @Test
    fun `an order reaches the engine although the page was drawn again`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val old = mount(open, content = items)
        mount(open, content = items)

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, old, pressedAt = 7L))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 2, renderToken = old, pressedAt = 7L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), input.injectedPresses)
        assertEquals(listOf(2), input.injectedSelections)
    }

    @Test
    fun `an order made on a page already replaced is dropped`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        val old = mount(open, content = items)
        mirror.publishPage((mirror.state.value as MirrorState.Projecting).page, emptyList(), mount = "another")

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

        for (purpose in listOf(MirrorPurpose.TriggerGarage(com.opensab.cluster.garage.GarageReference()), MirrorPurpose.CancelCrash)) {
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

    private fun assertNothingReachedTheMotorcycle() {
        assertEquals(emptyList<FunctionId>(), input.injectedPresses)
        assertEquals(emptyList<Int>(), input.injectedSelections)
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

    /** Back was meant for the dash that kept its screen, and a message has the screen since. */
    @Test
    fun `leaving does not wait for a handover and touches nothing that comes up meanwhile`() = runTest {
        observe()
        val answer = CompletableDeferred<Unit>()
        handoverAnswer = { answer.await(); Result.success(Unit) }
        mirror.publishClusterOwnsScreen()
        viewModel.sendIntent(RidingModeUiIntent.RequestHandover)
        runCurrent()

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Close)
            assertEquals(RidingModeUiEvent.Close, awaitItem())

            input.enterMode(DashboardMode.SAB_MODE)
            mount(MirrorAction(MirrorActionToken.DISMISS_MESSAGE, FunctionId.BACK, MirrorSlot.LEFT))
            answer.complete(Unit)
            runCurrent()
            expectNoEvents()
        }
        assertNothingReachedTheMotorcycle()
    }

    /** Whatever was on the screen when the rider left it, it was not the alert. */
    @Test
    fun `an alert the rider has not seen yet is not left behind`() = runTest {
        observe()
        crash.startCountdown()

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Close)
            runCurrent()
            expectNoEvents()
        }
        assertTrue(crash.state.value is CrashAlertState.Countdown)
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

    private fun doorPage(reference: GarageReference?) = mount(open.copy(purpose = MirrorPurpose.TriggerGarage(reference)))

    /** Asking for the screen can take as long as the motorcycle wants, and a door must not open then. */
    @Test
    fun `a door is held for the page that is up and does not wait for anything`() = runTest {
        observe()
        garage.open(backgroundScope)
        handoverAnswer = { CompletableDeferred<Result<Unit>>().await() }
        viewModel.sendIntent(RidingModeUiIntent.RequestHandover)
        doorPage(garage.present(GarageRoute.MENU, door))
        runCurrent()

        viewModel.sendIntent(RidingModeUiIntent.ConfirmGarage(requireNotNull(viewModel.uiState.value.garage.offer)))
        runCurrent()

        assertEquals(listOf(door), opened)
        assertEquals(GarageOutcome.SENT, viewModel.uiState.value.garage.feedback?.outcome)
        mount(open)
        runCurrent()
        assertEquals("said on another page it is about nothing", null, viewModel.uiState.value.garage.feedback)
    }

    @Test
    fun `a door whose page is gone, covered or cut off does not open`() = runTest {
        observe()
        garage.open(backgroundScope)
        val changes = listOf<() -> Unit>(
            { mount(open) },
            { mirror.publishPopUp(MirrorPopUp("call", "Alice", PopUpPriority.INCOMING_CALL, emptyList())) },
            { doorPage(garage.present(GarageRoute.MENU, door)) },
            { crash.startCountdown() },
            { session.value = SabSessionState.Disconnected },
        )
        for (change in changes) {
            mirror.publishPopUp(null)
            doorPage(garage.present(GarageRoute.MENU, door))
            runCurrent()
            val held = garage.shownOn(GarageRoute.MENU).value!!.view
            change()
            viewModel.sendIntent(RidingModeUiIntent.ConfirmGarage(held))
            runCurrent()
            assertTrue(opened.isEmpty())
        }
    }
}
