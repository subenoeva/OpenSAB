package com.opensab.app.ui.riding

import app.cash.turbine.test
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.FakeInputDispatcher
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

    private val viewModel by lazy {
        mainDispatcherRule.register(
            RidingModeViewModel(
                sabSessions = object : SabSessions {
                    override val state = session
                },
                projectionMirror = mirror,
                inputDispatcher = input,
                handoverCoordinator = object : ClusterHandoverCoordinator {
                    override suspend fun requestClusterHandover(): Result<Unit> {
                        handovers++
                        return Result.success(Unit)
                    }
                }
            )
        )
    }

    private fun TestScope.observe() {
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
        runCurrent()
    }

    private fun mount(vararg actions: MirrorAction, trail: List<String> = listOf("RootMenu", "Page")) =
        mirror.publishPage(MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, actions.toList()), trail)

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

        viewModel.sendIntent(RidingModeUiIntent.Press(FunctionId.SELECT, renderToken = 1))
        viewModel.sendIntent(RidingModeUiIntent.Select(index = 3, renderToken = 1))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), input.injectedPresses)
        assertEquals(listOf(3), input.injectedSelections)
    }

    @Test
    fun `back on a page presses back on the motorcycle and stays`() = runTest {
        observe()
        input.enterMode(DashboardMode.SAB_MODE)
        mount(MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT))

        viewModel.uiEvents.test {
            viewModel.sendIntent(RidingModeUiIntent.Back)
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
            viewModel.sendIntent(RidingModeUiIntent.Back)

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
