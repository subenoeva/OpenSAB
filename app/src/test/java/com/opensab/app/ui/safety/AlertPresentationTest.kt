package com.opensab.app.ui.safety

import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlertPresentationTest {

    private val run = AlertRunId("run")

    private fun shown(state: CrashAlertState, handlebarHeard: Boolean = true) =
        AlertSnapshot(run, state).presentation(handlebarHeard)!!

    private val everyState = listOf(
        CrashAlertState.Countdown(9), CrashAlertState.Countdown(9, isSimulation = true),
        CrashAlertState.SosSending, CrashAlertState.SosRetryPending, CrashAlertState.SosSent(),
        CrashAlertState.SosSent(isSimulation = true), CrashAlertState.SosFailed, CrashAlertState.SosUnconfirmed,
    )

    @Test
    fun `there is nothing to show without an alert`() {
        assertNull(AlertSnapshot.NONE.presentation(handlebarHeard = true))
    }

    @Test
    fun `every state says something of its own`() {
        assertEquals(everyState.size, everyState.map { shown(it).body }.toSet().size)
    }

    @Test
    fun `the button says what it does and is not there when it would do nothing`() {
        assertEquals(
            listOf(
                AlertButton.CANCEL_SOS, AlertButton.CANCEL_TEST,
                null, AlertButton.CANCEL_SOS, AlertButton.DISMISS,
                AlertButton.DISMISS, AlertButton.DISMISS, AlertButton.DISMISS,
            ),
            everyState.map { shown(it).button },
        )
    }

    @Test
    fun `a test says so from beginning to end`() {
        for (state in everyState) {
            val title = if (state.isSimulationState()) R.string.crash_alert_title_test else R.string.crash_alert_title
            assertEquals("$state", title, shown(state).title)
        }
    }

    @Test
    fun `only the countdown has seconds, and they are the controller's`() {
        assertEquals(listOf(9, 9), everyState.mapNotNull { shown(it).seconds })
    }

    @Test
    fun `the handlebar is offered only while it cancels and is heard`() {
        for (state in everyState) {
            assertEquals("$state", state.isCancellable, shown(state).offersHandlebar)
            assertFalse("$state", shown(state, handlebarHeard = false).offersHandlebar)
        }
    }

    @Test
    fun `the handlebar is heard only while the motorcycle shows our pages`() {
        val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)
        val projecting = MirrorState.Projecting(MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, emptyList()))

        assertTrue(isHandlebarHeard(connected, projecting))
        assertFalse(isHandlebarHeard(connected, MirrorState.ClusterOwnsScreen(handoverPending = false)))
        assertFalse("The page outlives the link", isHandlebarHeard(SabSessionState.Disconnected, projecting))
    }

    /** With nobody to write to, it must not end up saying that somebody was told. */
    @Test
    fun `an alert with no phone to dial ends as a failure`() = runTest {
        val sms = MockSmsSender()
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "", countdownSeconds = 15) },
        )
        controller.startCountdown()
        advanceTimeBy(15_001)
        runCurrent()

        val shown = controller.alert.value.presentation(handlebarHeard = false)!!
        assertEquals(R.string.crash_alert_failed, shown.body)
        assertEquals(AlertButton.DISMISS, shown.button)
        assertEquals(0, sms.sendCount)
    }
}
