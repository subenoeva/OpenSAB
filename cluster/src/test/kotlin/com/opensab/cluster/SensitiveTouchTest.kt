package com.opensab.cluster

import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GaragePromptPageProvider
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.RecordingGarageMenu
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.safety.CrashInterruptSource
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A plain touch on the phone never cancels a crash alert nor opens a door, even if the screen that
 * sent it is wrong. The handlebar keeps doing both. Real pages through the real engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SensitiveTouchTest {

    private val pressable = FunctionId.entries - setOf(FunctionId.MODE_SAB, FunctionId.MODE_HU)

    private class Rig(private val scope: TestScope, interruptSource: InterruptSource) {
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        private val projector = RecordingScreenProjector()
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Root", LiveScreenPresets.idle(0)) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = interruptSource,
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter
        )

        /** The strongest touch there is: made on the very frame the engine has mounted. */
        suspend fun touch(key: FunctionId) {
            input.injectMirrorPress(key, (mirror.state.value as MirrorState.Projecting).renderToken)
            scope.runCurrent()
        }

        /** One that names no frame, which only a screen that is wrong would send. */
        suspend fun touchWithoutFrame(key: FunctionId) {
            input.injectMirrorPress(key)
            scope.runCurrent()
        }

        suspend fun handlebar(key: FunctionId) {
            input.press(key)
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.showing(page: PageProvider): Rig = showing(object : InterruptSource {
        override val interrupting: Flow<PageProvider?> = MutableStateFlow(page)
    })

    private suspend fun TestScope.showing(interruptSource: InterruptSource): Rig {
        val rig = Rig(this, interruptSource)
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    private fun TestScope.crash() = CrashAlertController(
        alertScope = backgroundScope,
        smsSender = MockSmsSender(),
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = {
            CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 15)
        }
    )

    private fun TestScope.garage(opened: MutableList<String>) = GaragePromptController(
        garageGate(
            webhookClient = { action, _ ->
                opened += action.name
                GarageTriggerResult.Success(200)
            },
            secretStore = InMemoryGarageSecretStore(),
            cuePlayer = NoCuePlayer,
            scope = backgroundScope
        )
    ).apply {
        present(GarageAction(id = "a", name = "Home", url = "https://home.local/hook"))
    }

    @Test
    fun `no touch cancels a crash alert`() = runTest {
        for (simulation in listOf(true, false)) for (key in pressable) {
            val crash = crash()
            crash.startCountdown(isSimulation = simulation)
            val rig = showing(CrashInterruptSource(crash, englishReadyText))

            rig.touch(key)
            rig.touchWithoutFrame(key)

            assertTrue("$key, simulation $simulation", crash.state.value is CrashAlertState.Countdown)
            assertEquals("CrashCountdownPage", (rig.mirror.state.value as MirrorState.Projecting).page.pageName)
            rig.engine.stop()
        }
    }

    @Test
    fun `any handlebar press still cancels a crash alert`() = runTest {
        for (key in pressable) {
            val crash = crash()
            crash.startCountdown()
            val rig = showing(CrashInterruptSource(crash, englishReadyText))

            rig.handlebar(key)

            assertEquals("$key", CrashAlertState.Idle, crash.state.value)
            rig.engine.stop()
        }
    }

    @Test
    fun `a touch does not open the garage and the handlebar does`() = runTest {
        val opened = mutableListOf<String>()
        val controller = garage(opened)
        val rig = showing(GaragePromptPageProvider(controller, englishReadyText))

        rig.touch(FunctionId.SELECT)
        assertEquals(emptyList<String>(), opened)
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        rig.handlebar(FunctionId.SELECT)
        assertEquals(listOf("Home"), opened)
    }

    @Test
    fun `a touch opens no door from the garage menu and the handlebar does`() = runTest {
        val menu = RecordingGarageMenu()
        val doors = listOf("Home", "Office").map { GarageAction(id = it, name = it, url = "https://home.local/$it") }
        val rig = showing(menu.page(MutableStateFlow(doors), englishClusterText))

        rig.touch(FunctionId.NEXT)
        for (key in pressable - setOf(FunctionId.BACK, FunctionId.MENU)) rig.touch(key)
        assertEquals(emptyList<GarageAction>(), menu.fired)

        rig.handlebar(FunctionId.SELECT)
        assertEquals(1, menu.fired.size)
    }

    @Test
    fun `a touch still dismisses the garage prompt`() = runTest {
        val controller = garage(mutableListOf())
        val rig = showing(GaragePromptPageProvider(controller, englishReadyText))

        rig.touch(FunctionId.BACK)

        assertEquals(null, controller.activePrompt.value)
    }

    @Test
    fun `the crash page says what its action is for`() = runTest {
        val crash = crash()
        val page = CrashCountdownPageProvider(crash, englishReadyText)
        crash.startCountdown()

        val action = page.mirror().actions.single()

        assertEquals(MirrorPurpose.CancelCrash, action.purpose)
        assertTrue(action.enabled)
    }
}
