package com.opensab.app.ui.riding

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.garage.garageTouch
import com.opensab.app.ui.dashboard.mirror.drawingFor
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.CallInterruptSource
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Answering, rejecting and hanging up from riding mode, through the real engine and the real call
 * manager: a touch is for the call that was under the finger as it went down, or for nobody.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RidingModeCallTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private inner class Rig(private val test: TestScope) {
        private val bus = CallNotificationBus()
        private val phone = CallNotificationDriver(bus)
        private val manager = DefaultCallManager(bus, NoAudioFocus) { test.testScheduler.currentTime }
        private val projector = RecordingScreenProjector()
        private val input = FakeInputDispatcher()
        private val mirror = ProjectionMirror()
        val done = mutableListOf<String>()

        private val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Home", LiveScreenPresets.idle(0)) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = CallInterruptSource(manager.activeCall, MutableStateFlow(InboundCallMode.ALERT)) {
                CallPageProvider(manager.activeCall, englishClusterText, manager, null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        private val viewModel = mainDispatcherRule.register(
            RidingModeViewModel(
                sabSessions = object : SabSessions {
                    override val state = MutableStateFlow<SabSessionState>(
                        SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)
                    )
                },
                projectionMirror = mirror,
                inputDispatcher = input,
                crashAlertController = CrashAlertController(
                    alertScope = test.backgroundScope,
                    smsSender = MockSmsSender(),
                    cuePlayer = NoCuePlayer,
                    clockMillis = { test.testScheduler.currentTime },
                    currentSettings = { CrashAlertSettings() }
                ),
                handoverCoordinator = object : ClusterHandoverCoordinator {
                    override suspend fun requestClusterHandover(): Result<Unit> = Result.success(Unit)
                },
                garage = garageTouch()
            )
        )

        val shown get() = mirror.state.value as MirrorState.Projecting

        suspend fun start() {
            manager.start(test.backgroundScope)
            engine.start(input, test.backgroundScope)
            test.runCurrent()
            input.enterMode(DashboardMode.SAB_MODE)
            test.runCurrent()
        }

        fun rings(name: String) = post(name, callType = 1)
        fun talking(name: String) = post(name, callType = 2)
        fun ends(name: String) = phone.remove(name)

        private fun post(name: String, callType: Int) = phone.post(
            callerName = name,
            callType = callType,
            key = name,
            commands = object : CallCommands {
                override fun answer() = done.add("answer $name")
                override fun reject() = done.add("reject $name")
                override fun disconnect() = done.add("hang up $name")
            }
        )

        fun pass(millis: Long) {
            test.advanceTimeBy(millis)
            test.runCurrent()
        }

        /** The finger goes down on [key] now, and what it asks for is sent whenever the test says. */
        fun fingerOn(key: FunctionId): () -> Unit {
            val touched = shown
            val at = System.nanoTime()
            return {
                val action = touched.page.actions.first { it.functionId == key }
                val drawing = action.drawingFor(touched = touched.renderToken, latest = shown.renderToken)
                viewModel.sendIntent(RidingModeUiIntent.Press(key, drawing, at))
                test.runCurrent()
            }
        }
    }

    private class Case(
        val name: String,
        val key: FunctionId,
        val expected: String?,
        val meanwhile: Rig.() -> Unit,
        val before: Rig.() -> Unit
    )

    @Test
    fun `a touch is for the call that was under the finger, or for nobody`() {
        val wrong = mutableListOf<String>()
        for (case in listOf(
            Case("nothing changes", FunctionId.BACK, "hang up Ana", {}) { talking("Ana") },
            Case("nothing changes", FunctionId.BACK, "reject Ana", {}) { rings("Ana") },
            Case("nothing changes", FunctionId.SELECT, "answer Ana", {}) { rings("Ana") },
            Case("Luis comes in", FunctionId.BACK, "hang up Ana", { rings("Luis") }) { talking("Ana") },
            Case("Luis comes in", FunctionId.BACK, "reject Ana", { rings("Luis") }) { rings("Ana") },
            Case("Luis comes in", FunctionId.SELECT, "answer Ana", { rings("Luis") }) { rings("Ana") },
            Case("Luis takes over", FunctionId.BACK, null, { rings("Luis"); ends("Ana") }) { talking("Ana") },
            Case("Luis takes over", FunctionId.SELECT, null, { rings("Luis"); ends("Ana") }) { rings("Ana") },
            Case("Luis gives up", FunctionId.BACK, null, { ends("Luis") }) { talking("Ana"); rings("Luis") },
            Case("Luis gives up and calls again", FunctionId.SELECT, null, { ends("Luis"); rings("Luis") }) { talking("Ana"); rings("Luis") },
            Case("answered elsewhere", FunctionId.BACK, "hang up Ana", { talking("Ana") }) { rings("Ana") },
            Case("answered elsewhere", FunctionId.SELECT, null, { talking("Ana") }) { rings("Ana") }
        )) for (late in listOf(0L, 300L, HOLD_MILLIS)) runTest {
            val rig = Rig(this).apply { start() }
            case.before(rig)
            rig.pass(1_500)
            val lift = rig.fingerOn(case.key)
            case.meanwhile(rig)
            if (late > 0) rig.pass(late)
            lift()
            if (rig.done != listOfNotNull(case.expected)) {
                wrong += "${case.name}, ${case.key}, $late ms: ${rig.done} and not ${case.expected}"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
