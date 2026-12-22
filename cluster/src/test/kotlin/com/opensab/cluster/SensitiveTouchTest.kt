package com.opensab.cluster

import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GaragePromptPageProvider
import com.opensab.cluster.garage.GaragePromptStatus
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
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

    private class Rig(private val scope: TestScope, claim: PageProvider) {
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val claims = MutableStateFlow<PageProvider?>(claim)
        private val projector = RecordingScreenProjector()
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Root", LiveScreenPresets.idle(0)) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = claims
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        /** The strongest touch there is: made on the very frame the engine has mounted. */
        suspend fun touch(key: FunctionId) {
            input.injectMirrorPress(key, (mirror.state.value as MirrorState.Projecting).renderToken)
            scope.runCurrent()
        }

        suspend fun handlebar(key: FunctionId) {
            input.press(key)
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.showing(page: PageProvider): Rig {
        val rig = Rig(this, page)
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    private fun TestScope.crash() = CrashAlertController(
        smsSender = MockSmsSender(),
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = {
            CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 15)
        }
    ).apply { attach(backgroundScope) }

    private fun TestScope.garage(opened: MutableList<String>) = GaragePromptController(
        webhookClient = { action, _ ->
            opened += action.name
            GarageTriggerResult.Success(200)
        },
        secretStore = InMemoryGarageSecretStore(),
        cuePlayer = NoCuePlayer
    ).apply {
        attach(backgroundScope)
        present(GarageAction(id = "a", name = "Home", url = "https://home.local/hook"))
    }

    @Test
    fun `no touch cancels a crash alert`() = runTest {
        for (simulation in listOf(true, false)) for (key in pressable) {
            val crash = crash()
            crash.startCountdown(isSimulation = simulation)
            val rig = showing(CrashCountdownPageProvider(crash))

            rig.touch(key)

            assertTrue("$key, simulation $simulation", crash.state.value is CrashAlertState.Countdown)
            assertEquals("CrashCountdownPage", (rig.mirror.state.value as MirrorState.Projecting).page.pageName)
            rig.engine.stop()
            crash.detach()
        }
    }

    @Test
    fun `any handlebar press still cancels a crash alert`() = runTest {
        for (key in pressable) {
            val crash = crash()
            crash.startCountdown()
            val rig = showing(CrashCountdownPageProvider(crash))

            rig.handlebar(key)

            assertEquals("$key", CrashAlertState.Idle, crash.state.value)
            rig.engine.stop()
        }
    }

    @Test
    fun `a touch does not open the garage and the handlebar does`() = runTest {
        val opened = mutableListOf<String>()
        val controller = garage(opened)
        val rig = showing(GaragePromptPageProvider(controller))

        rig.touch(FunctionId.SELECT)
        assertEquals(emptyList<String>(), opened)
        assertEquals(GaragePromptStatus.WAITING_CONFIRM, controller.activePrompt.value?.status)

        rig.handlebar(FunctionId.SELECT)
        assertEquals(listOf("Home"), opened)
    }

    @Test
    fun `a touch still dismisses the garage prompt`() = runTest {
        val controller = garage(mutableListOf())
        val rig = showing(GaragePromptPageProvider(controller))

        rig.touch(FunctionId.BACK)

        assertEquals(null, controller.activePrompt.value)
    }

    @Test
    fun `the crash page says what its action is for`() = runTest {
        val crash = crash()
        val page = CrashCountdownPageProvider(crash)
        crash.startCountdown()

        val action = page.mirror().actions.single()

        assertEquals(MirrorPurpose.CancelCrash, action.purpose)
        assertTrue(action.enabled)
    }
}
