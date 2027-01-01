package com.opensab.cluster.safety

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tachometer may own the screen when the rider falls; a press that arrives must still count. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashOffScreenPressTest {

    private class Rig(test: TestScope, scope: CoroutineScope) {
        var sent = 0
        val alertCues = MockCuePlayer()
        val projector = RecordingScreenProjector()
        val input = FakeInputDispatcher()
        val controller = CrashAlertController(
            alertScope = scope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent++
                    return true
                }
            },
            cuePlayer = alertCues,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15)
            },
        )
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Root", LiveScreenPresets.callStandby(1, "Home", "Ready")) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = CrashInterruptSource(controller, englishReadyText),
            pageVoice = null,
            cuePlayer = MockCuePlayer(),
            routeWriter = englishRouteWriter,
        ).apply { start(input, scope) }
    }

    private val testScope = TestScope(UnconfinedTestDispatcher())

    @Test
    fun aPressCancelsAudiblyAfterTheClusterTookTheScreenBack() = testScope.runTest {
        val rig = Rig(this, backgroundScope)
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.enterMode(DashboardMode.HU_MODE)
        val framesBefore = rig.projector.frames.size
        rig.controller.startCountdown()

        rig.input.press(FunctionId.BACK)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
        assertEquals(1, rig.alertCues.played.count { it == Cue.LEAVE })
        advanceTimeBy(20_000)
        assertEquals(0, rig.sent)
        assertEquals("The native screen must not be written", framesBefore, rig.projector.frames.size)
    }

    @Test
    fun aPressCancelsWhenTheScreenWasNeverHandedOver() = testScope.runTest {
        val rig = Rig(this, backgroundScope)
        rig.controller.startCountdown()

        rig.input.press(FunctionId.SELECT)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
    }

    @Test
    fun aPressCancelsWhileProjectionIsSuspended() = testScope.runTest {
        val rig = Rig(this, backgroundScope)
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.engine.setSuspended(true)
        rig.controller.startCountdown()

        rig.input.press(FunctionId.MENU)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
    }

    @Test
    fun aPressWithNoAlertStillDoesNothingOffScreen() = testScope.runTest {
        val rig = Rig(this, backgroundScope)
        rig.input.press(FunctionId.SELECT)

        rig.controller.startCountdown()

        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        assertEquals(0, rig.projector.frames.size)
    }
}
