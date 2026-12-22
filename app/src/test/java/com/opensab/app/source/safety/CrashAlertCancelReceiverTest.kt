package com.opensab.app.source.safety

import com.opensab.cluster.cancelShown
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashAlertCancelReceiverTest {

    private fun TestScope.controller() = CrashAlertController(
        alertScope = backgroundScope,
        smsSender = MockSmsSender(),
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = { CrashAlertSettings(true, "Ana", "+34600111222", 15) },
    )

    @Test
    fun theButtonOfAnEarlierNotificationDoesNotReachANewAlert() = runTest {
        val controller = controller()
        controller.startCountdown()
        val old = controller.alert.value.runId?.value
        controller.cancelShown()
        controller.startCountdown()

        assertFalse(cancelFromNotification(controller, old, isSimulation = false))
        assertEquals(CrashAlertState.Countdown(15), controller.state.value)

        assertTrue(cancelFromNotification(controller, controller.alert.value.runId?.value, isSimulation = false))
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun aButtonThatNamesNoAlertCancelsNothing() = runTest {
        val controller = controller()
        controller.startCountdown()

        assertFalse(cancelFromNotification(controller, null, isSimulation = false))
        assertEquals(CrashAlertState.Countdown(15), controller.state.value)
    }
}
