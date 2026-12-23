package com.opensab.app.ui.dashboard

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
import com.opensab.app.ui.dashboard.mirror.ClusterMirrorCard
import com.opensab.app.ui.dashboard.mirror.ui
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A tap on the mirrored Cancel reaches the alert the finger went down on, or none. One on a call, that call. */
@RunWith(AndroidJUnit4::class)
class MirrorAlertTapTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var state by mutableStateOf(drawing(AlertRunId("first"), seconds = 15, token = 1))
    private val cancelled = mutableListOf<AlertRunId>()
    private val dismissed = mutableListOf<AlertRunId>()
    private val pressed = mutableListOf<FunctionId>()
    private val pressedOn = mutableListOf<Long>()

    private fun drawing(
        run: AlertRunId?,
        seconds: Int,
        token: Long,
        purpose: MirrorPurpose = if (run == null) MirrorPurpose.Ordinary else MirrorPurpose.CancelCrash,
    ) = MirrorState.Projecting(
        page = MirrorPage(
            pageName = "Page",
            title = "SOS",
            lines = listOf("${seconds}s"),
            accent = ColorId.NEGATIVE,
            actions = listOf(
                MirrorAction(MirrorActionToken.DISMISS, FunctionId.SELECT, MirrorSlot.PRIMARY, purpose = purpose)
            ),
            alertRun = run,
        ),
        renderToken = token,
    )

    private fun call(name: String, back: MirrorActionToken, token: Long) = MirrorState.Projecting(
        page = MirrorPage(
            pageName = "CallPage",
            title = "Phone",
            lines = listOf(name),
            accent = ColorId.NEGATIVE,
            actions = listOf(MirrorAction(back, FunctionId.BACK, MirrorSlot.LEFT, subject = name)),
        ),
        renderToken = token,
    )

    /** Finger down on [on], then [next] is drawn, then finger up. */
    private fun tapWhileItTurnsInto(next: MirrorState.Projecting, on: MirrorActionToken = MirrorActionToken.DISMISS) {
        composeTestRule.setContent {
            ClusterMirrorCard(
                state = state,
                onAction = { functionId, renderToken, _ ->
                    pressed += functionId
                    pressedOn += renderToken
                },
                onCancelAlert = { cancelled += it },
                onDismissAlert = { dismissed += it },
                onRequestHandover = {},
            )
        }
        val label = ApplicationProvider.getApplicationContext<Context>().getString(
            when (state.page.actions.single().purpose) {
                MirrorPurpose.CancelCrash -> R.string.mirror_action_cancel_alert
                else -> on.ui().labelRes
            }
        )
        val button = composeTestRule.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onRoot().performTouchInput { down(button) }
        composeTestRule.runOnIdle { state = next }
        composeTestRule.waitForIdle()
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    @Test
    fun aSecondThatPassesDoesNotLoseTheTap() {
        tapWhileItTurnsInto(drawing(AlertRunId("first"), seconds = 14, token = 2))
        assertEquals(listOf(AlertRunId("first")), cancelled)
        assertEquals("Nor does it press the page underneath", emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aModalThatAppearsDoesNotLoseTheTap() {
        val popUp = MirrorPopUp("low-battery", "Low battery", PopUpPriority.SYSTEM_NOTIFICATION, emptyList())
        tapWhileItTurnsInto(state.copy(popUp = popUp))
        assertEquals(listOf(AlertRunId("first")), cancelled)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aTapThatBeganOnAnotherAlertDoesNothing() {
        tapWhileItTurnsInto(drawing(AlertRunId("second"), seconds = 15, token = 2))
        assertEquals(emptyList<AlertRunId>(), cancelled)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aTapOnACallIsForTheOneTheFingerWentDownOn() {
        state = call("Ana", MirrorActionToken.HANG_UP, token = 1)
        tapWhileItTurnsInto(call("Luis", MirrorActionToken.REJECT_CALL, token = 2), on = MirrorActionToken.HANG_UP)
        assertEquals(listOf(FunctionId.BACK), pressed)
        assertEquals(listOf(1L), pressedOn)
    }

    @Test
    fun aTapThatBeganBeforeTheCallDoesNotTouchIt() {
        state = drawing(null, seconds = 0, token = 1).let { home ->
            home.copy(page = home.page.copy(actions = listOf(MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT))))
        }
        tapWhileItTurnsInto(call("Luis", MirrorActionToken.REJECT_CALL, token = 2), on = MirrorActionToken.GO_BACK)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aTapThatBeganOnAnotherPageDoesNothing() {
        state = drawing(null, seconds = 0, token = 1)
        tapWhileItTurnsInto(drawing(AlertRunId("first"), seconds = 15, token = 2))
        assertEquals(emptyList<AlertRunId>(), cancelled)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun theOutcomeIsDismissedAndNotCancelled() {
        state = drawing(AlertRunId("first"), seconds = 0, token = 1, purpose = MirrorPurpose.DismissCrash)
        tapWhileItTurnsInto(state.copy(renderToken = 2))
        assertEquals(listOf(AlertRunId("first")), dismissed)
        assertEquals(emptyList<AlertRunId>(), cancelled)
        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun aCancelDoesNotTurnIntoADismissUnderTheFinger() {
        tapWhileItTurnsInto(drawing(AlertRunId("first"), seconds = 0, token = 2, purpose = MirrorPurpose.DismissCrash))
        assertEquals(emptyList<AlertRunId>(), dismissed)
        assertEquals(emptyList<AlertRunId>(), cancelled)
    }
}
