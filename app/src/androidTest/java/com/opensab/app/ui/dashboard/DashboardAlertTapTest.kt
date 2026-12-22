package com.opensab.app.ui.dashboard

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A tap on Cancel reaches the alert the finger went down on, or none, and nothing underneath. */
@RunWith(AndroidJUnit4::class)
class DashboardAlertTapTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var state by mutableStateOf(DashboardUiState())
    private val intents = mutableListOf<DashboardUiIntent>()

    private val cancelLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.riding_cancel_sos)

    private val dashboard = DashboardUiState(
        sessionState = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1),
        sessionGeneration = 1,
        mirrorState = MirrorState.Projecting(MirrorPage("Page", "SOS", emptyList(), ColorId.NEGATIVE, emptyList())),
    )

    private fun drawing(run: String, seconds: Int) =
        dashboard.copy(alert = AlertSnapshot(AlertRunId(run), CrashAlertState.Countdown(seconds)))

    private fun show(initial: DashboardUiState) {
        state = initial
        composeTestRule.setContent {
            DashboardLiveScreen(
                state = state,
                onIntent = { if (it != DashboardUiIntent.RefreshPermissions) intents += it },
            )
        }
    }

    private fun cancelButton(): Offset =
        composeTestRule.onNodeWithText(cancelLabel).fetchSemanticsNode().boundsInRoot.center

    /** Finger down on what is drawn, then [next] is drawn, then finger up. */
    private fun tapWhileItTurnsInto(next: DashboardUiState, at: Offset = cancelButton()) {
        composeTestRule.onRoot().performTouchInput { down(at) }
        composeTestRule.runOnIdle { state = next }
        composeTestRule.waitForIdle()
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    private val cancelledFirst = listOf(DashboardUiIntent.CancelCrashAlert(AlertRunId("first")))

    @Test
    fun aSecondThatPassesDoesNotLoseTheTap() {
        show(drawing("first", seconds = 15))
        tapWhileItTurnsInto(drawing("first", seconds = 14))
        assertEquals(cancelledFirst, intents)
    }

    @Test
    fun aModalThatAppearsDoesNotLoseTheTap() {
        show(drawing("first", seconds = 15))
        val popUp = MirrorPopUp("low-battery", "Low battery", PopUpPriority.SYSTEM_NOTIFICATION, emptyList())
        tapWhileItTurnsInto(state.copy(mirrorState = (state.mirrorState as MirrorState.Projecting).copy(popUp = popUp)))
        assertEquals(cancelledFirst, intents)
    }

    @Test
    fun aTapThatBeganOnAnotherAlertDoesNothing() {
        show(drawing("first", seconds = 15))
        tapWhileItTurnsInto(drawing("second", seconds = 15))
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun aTapThatBeganOnTheDashboardDoesNothing() {
        show(drawing("first", seconds = 15))
        val button = cancelButton()
        composeTestRule.runOnIdle { state = dashboard }
        composeTestRule.waitForIdle()

        tapWhileItTurnsInto(drawing("first", seconds = 14), at = button)

        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun aTapThatOutlivesTheAlertDoesNotReachTheDashboard() {
        show(drawing("first", seconds = 15))
        tapWhileItTurnsInto(dashboard)
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    /** The cluster on its own screen or no link at all: the alert does not depend on either. */
    @Test
    fun theButtonIsThereWithoutTheMirrorAndOnlyWhileItCanStopSomething() {
        show(drawing("first", seconds = 15))
        for (mirror in listOf(MirrorState.Idle, MirrorState.ClusterOwnsScreen())) {
            composeTestRule.runOnIdle { state = state.copy(mirrorState = mirror, sessionState = SabSessionState.Disconnected) }
            composeTestRule.onNodeWithText(cancelLabel).assertIsDisplayed().assertHeightIsAtLeast(96.dp)
        }

        composeTestRule.runOnIdle { state = state.copy(alert = state.alert.copy(state = CrashAlertState.SosSending)) }
        composeTestRule.onNodeWithText(cancelLabel).assertDoesNotExist()
    }
}
