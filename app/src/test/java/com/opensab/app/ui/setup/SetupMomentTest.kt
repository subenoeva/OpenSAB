package com.opensab.app.ui.setup

import android.media.AudioManager
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupMomentTest {

    private fun isQuiet(
        session: SabSessionState = SabSessionState.Disconnected,
        alert: CrashAlertState = CrashAlertState.Idle,
        call: CallInfo? = null,
        audioMode: Int = AudioManager.MODE_NORMAL,
    ) = LiveSetupMoment.isQuiet(session, alert, call, audioMode)

    @Test
    fun `it comes up only when nothing else is going on`() {
        assertTrue(isQuiet())
        assertTrue("a motorcycle that could not be reached", isQuiet(session = SabSessionState.Error(Exception())))
        assertFalse("one on its way", isQuiet(session = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU)))
        assertFalse("an alert", isQuiet(alert = CrashAlertState.Countdown(10)))
        assertFalse("how an alert ended", isQuiet(alert = CrashAlertState.SosFailed))
        assertFalse("a call it knows of", isQuiet(call = CallInfo("Ana", "", CallStatus.RINGING)))
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            assertFalse("a call it was not told of", isQuiet(audioMode = mode))
        }
    }
}
