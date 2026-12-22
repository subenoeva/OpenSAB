package com.opensab.app.ui.safety

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The finger goes down and up through the root, as it does on a phone whose content changes under it. */
@RunWith(AndroidJUnit4::class)
class CrashAlertActivityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val first = AlertRunId("first")
    private val second = AlertRunId("second")
    private var alert by mutableStateOf(AlertSnapshot(first, CrashAlertState.Countdown(15)))
    private val cancelled = mutableListOf<Pair<AlertRunId, Boolean>>()

    private fun showAlert() = composeTestRule.setContent {
        CrashAlertScreen(alert) { runId, isSimulation -> cancelled += runId to isSimulation }
    }

    private fun pressCancel() {
        val label = ApplicationProvider.getApplicationContext<Context>().getString(R.string.crash_alert_cancel)
        val button = composeTestRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onRoot().performTouchInput { down(button) }
        composeTestRule.waitForIdle()
    }

    private fun release() {
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    private fun change(next: AlertSnapshot) {
        composeTestRule.runOnIdle { alert = next }
        composeTestRule.waitForIdle()
    }

    @Test
    fun aTickDuringThePressDoesNotLoseIt() {
        showAlert()
        pressCancel()
        change(AlertSnapshot(first, CrashAlertState.Countdown(14)))
        release()

        assertEquals(listOf(first to false), cancelled)
    }

    @Test
    fun aPressThatBeganOnAnotherAlertCancelsNothing() {
        showAlert()
        pressCancel()
        change(AlertSnapshot(second, CrashAlertState.Countdown(15)))
        release()

        assertEquals(emptyList<Pair<AlertRunId, Boolean>>(), cancelled)

        pressCancel()
        release()
        assertEquals(listOf(second to false), cancelled)
    }

    @Test
    fun aPressReleasedOnceTheSmsIsCommittedCancelsNothing() {
        showAlert()
        pressCancel()
        change(AlertSnapshot(first, CrashAlertState.SosSending))
        release()

        assertEquals(emptyList<Pair<AlertRunId, Boolean>>(), cancelled)
    }

    @Test
    fun theWaitForARetryCanBeCancelled() {
        alert = AlertSnapshot(first, CrashAlertState.SosRetryPending)
        showAlert()
        pressCancel()
        release()

        assertEquals(listOf(first to false), cancelled)
    }
}
