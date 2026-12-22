package com.opensab.app.ui.riding

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What a finger does when the page changes under it, and what it can never do. */
@RunWith(AndroidJUnit4::class)
class RidingInputTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val intents = mutableListOf<RidingModeUiIntent>()
    private var state by mutableStateOf(RidingModeUiState())

    private fun show(initial: RidingModeUiState) {
        state = initial
        composeTestRule.setContent { RidingModeScreen(state = state, onIntent = { intents += it }) }
    }

    private fun live(
        vararg actions: MirrorAction,
        lines: List<String> = listOf("Line"),
        content: MirrorContent = MirrorContent.Lines,
        renderToken: Long = 1,
        alert: CrashAlertState = CrashAlertState.Idle
    ) = RidingModeUiState(
        RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage("Page", "Title", lines, ColorId.BLUE, actions.toList(), content),
                trail = listOf("RootMenu", "Page"),
                delivery = MirrorDelivery.Confirmed,
                renderToken = renderToken
            )
        ),
        alert
    )

    private fun action(token: MirrorActionToken, purpose: MirrorPurpose = MirrorPurpose.Ordinary) =
        MirrorAction(token, FunctionId.SELECT, MirrorSlot.PRIMARY, purpose = purpose)

    private fun items(selected: Int) = MirrorContent.Items(
        listOf(MirrorItem("First", accent = ColorId.BLUE), MirrorItem("Second", accent = ColorId.BLUE)), selected
    )

    private fun pad(label: Int) = composeTestRule.onNodeWithContentDescription(
        context.getString(R.string.cd_mirror_action, context.getString(label))
    )

    @Test
    fun aTouchDiesWhenItsButtonBecomesAnother() {
        show(live(action(MirrorActionToken.DISMISS)))
        pad(R.string.mirror_action_dismiss).performTouchInput { down(center) }

        state = live(action(MirrorActionToken.OPEN), renderToken = 2)
        pad(R.string.mirror_action_open).performTouchInput { up() }

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    @Test
    fun aTouchSurvivesARedrawOfTheSameThing() {
        show(live(action(MirrorActionToken.OPEN)))
        pad(R.string.mirror_action_open).performTouchInput { down(center) }

        state = live(action(MirrorActionToken.OPEN), renderToken = 2)
        pad(R.string.mirror_action_open).performTouchInput { up() }

        assertEquals(listOf(RidingModeUiIntent.Press(FunctionId.SELECT, 2)), intents)
    }

    @Test
    fun aTouchOnAnEntryDiesWhenTheCursorReachesItFirst() {
        show(live(action(MirrorActionToken.OPEN), content = items(0)))
        composeTestRule.onNodeWithText("Second").performTouchInput { down(center) }

        state = live(action(MirrorActionToken.OPEN), content = items(1), renderToken = 2)
        composeTestRule.onNodeWithText("Second").performTouchInput { up() }

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    /** The second tap lands on what the first one opened, and says so by its token. */
    @Test
    fun twoQuickTapsNameTheFrameEachOneSaw() {
        show(live(action(MirrorActionToken.OPEN)))
        pad(R.string.mirror_action_open).performClick()
        pad(R.string.mirror_action_open).performClick()
        state = live(action(MirrorActionToken.OPEN), renderToken = 2)
        pad(R.string.mirror_action_open).performClick()

        assertEquals(listOf(1L, 1L, 2L), intents.map { (it as RidingModeUiIntent.Press).renderToken })
    }

    @Test
    fun theSystemBackIsHandedOverAndNeverLeavesByItself() {
        show(live(action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash), alert = CrashAlertState.Countdown(9)))

        Espresso.pressBack()

        assertEquals(listOf(RidingModeUiIntent.Back), intents)
    }

    @Test
    fun anAlertOffersOnlyTheButtonThatNamesWhatItCancels() {
        val alert = CrashAlertState.Countdown(9)
        show(live(action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash), alert = alert))

        composeTestRule.onNodeWithContentDescription(context.getString(R.string.riding_close)).assertDoesNotExist()
        pad(R.string.mirror_action_dismiss).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.riding_cancel_sos)).performClick()

        assertEquals(listOf(RidingModeUiIntent.CancelAlert(alert)), intents)
    }

    @Test
    fun theCountdownTickingDoesNotEatTheCancel() {
        val cancel = action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash)
        show(live(cancel, lines = listOf("9"), alert = CrashAlertState.Countdown(9)))
        val button = composeTestRule.onNodeWithText(context.getString(R.string.riding_cancel_sos))
        button.performTouchInput { down(center) }

        state = live(cancel, lines = listOf("8"), renderToken = 2, alert = CrashAlertState.Countdown(8))
        button.performTouchInput { up() }

        assertEquals(listOf(RidingModeUiIntent.CancelAlert(CrashAlertState.Countdown(8))), intents)
    }

    @Test
    fun aTouchMeantForTheTestDoesNotCancelTheRealAlert() {
        val cancel = action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash)
        show(live(cancel, alert = CrashAlertState.Countdown(9, isSimulation = true)))
        composeTestRule.onNodeWithText(context.getString(R.string.riding_cancel_test)).performTouchInput { down(center) }

        state = live(cancel, renderToken = 2, alert = CrashAlertState.Countdown(15))
        composeTestRule.onNodeWithText(context.getString(R.string.riding_cancel_sos)).performTouchInput { up() }

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    @Test
    fun aDoorHasNoButtonAndSendsTheRiderToTheHandlebar() {
        val garage = action(MirrorActionToken.OPEN, MirrorPurpose.TriggerGarage("a"))
        show(live(garage))

        pad(R.string.mirror_action_open).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.riding_garage_handlebar)).assertExists()

        state = live(garage, content = items(0))
        composeTestRule.onNode(hasText("First") and hasClickAction()).assertIsNotEnabled()
        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }
}
