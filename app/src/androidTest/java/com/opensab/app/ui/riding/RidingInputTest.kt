package com.opensab.app.ui.riding

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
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
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpPriority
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

    /** When the finger went down, and the moments the orders say they were made. */
    private var downAt = 0L
    private val moments = mutableListOf<Long>()

    private fun record(intent: RidingModeUiIntent) {
        when (intent) {
            is RidingModeUiIntent.Press -> moments += intent.pressedAt
            is RidingModeUiIntent.Select -> moments += intent.pressedAt
            else -> Unit
        }
        intents += intent.undated()
    }

    private fun show(initial: RidingModeUiState) {
        state = initial
        composeTestRule.setContent {
            Box(Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes
                            .firstOrNull { it.changedToDown() }?.let { downAt = it.uptimeMillis * 1_000_000 }
                    }
                }
            }) { RidingModeScreen(state = state, onIntent = ::record) }
        }
    }

    private fun live(
        vararg actions: MirrorAction,
        lines: List<String> = listOf("Line"),
        content: MirrorContent = MirrorContent.Lines,
        renderToken: Long = 1,
        alert: AlertSnapshot = AlertSnapshot.NONE,
        mount: Any = "page"
    ) = RidingModeUiState(
        RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage("Page", "Title", lines, ColorId.BLUE, actions.toList(), content, alert.runId),
                trail = listOf("RootMenu", "Page"),
                delivery = MirrorDelivery.Confirmed,
                renderToken = renderToken,
                mount = mount
            )
        ),
        alert
    )

    private fun action(token: MirrorActionToken, purpose: MirrorPurpose = MirrorPurpose.Ordinary) =
        MirrorAction(token, FunctionId.SELECT, MirrorSlot.PRIMARY, purpose = purpose)

    private fun items(selected: Int) = MirrorContent.Items(
        listOf(MirrorItem("First", accent = ColorId.BLUE, subject = 1), MirrorItem("Second", accent = ColorId.BLUE, subject = 2)), selected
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

        assertEquals(listOf(RidingModeUiIntent.Press(FunctionId.SELECT, 2, 0L)), intents)
    }

    /** All of them read the same: only what they are tells them apart. */
    @Test
    fun aTouchDiesWhenItsButtonIsForAnotherObjectOrPage() {
        val dismiss = action(MirrorActionToken.DISMISS_MESSAGE)
        show(live(dismiss.copy(subject = "a message")))
        for (next in listOf(
            live(dismiss.copy(subject = "the next message"), renderToken = 2),
            live(dismiss.copy(subject = "a message"), renderToken = 3, mount = "the page back")
        )) {
            state = live(dismiss.copy(subject = "a message"))
            pad(R.string.mirror_action_dismiss_message).performTouchInput { down(center) }
            state = next
            pad(R.string.mirror_action_dismiss_message).performTouchInput { up() }

            assertEquals(emptyList<RidingModeUiIntent>(), intents)
        }
    }

    /** Finger down on [button], then each of [next] in turn, then finger up. */
    private fun touchWhileItTurnsInto(button: SemanticsNodeInteraction, vararg next: RidingModeUiState) {
        val at = button.fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onRoot().performTouchInput { down(at) }
        for (drawing in next) {
            composeTestRule.runOnIdle { state = drawing }
            composeTestRule.waitForIdle()
        }
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    @Test
    fun theHeaderButtonDiesWithItsPage() {
        val menu = MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        show(live(menu))
        val button = composeTestRule.onNodeWithContentDescription(context.getString(R.string.mirror_action_open_root_menu))

        touchWhileItTurnsInto(button, live(menu, renderToken = 2, mount = "another"))

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    @Test
    fun losingTheScreenVoidsTheTouchEvenIfItComesBack() {
        val page = live(action(MirrorActionToken.OPEN))
        show(page)

        touchWhileItTurnsInto(
            pad(R.string.mirror_action_open), RidingModeUiState(RidingStage.DashKeepsScreen(overdue = false)), page
        )

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    @Test
    fun aNoticeInThePlaceOfAnotherDoesNotTakeItsTouch() {
        fun notice(subject: Long): RidingModeUiState {
            val page = (live(action(MirrorActionToken.OPEN), renderToken = subject).stage as RidingStage.Live).mirror
            val dismiss = MirrorAction(MirrorActionToken.DISMISS, FunctionId.BACK, MirrorSlot.LEFT, subject = subject)
            val popUp = MirrorPopUp("notice", "Notice", PopUpPriority.SYSTEM_NOTIFICATION, listOf(dismiss))
            return RidingModeUiState(RidingStage.Live(page.copy(popUp = popUp)))
        }
        show(notice(1))

        touchWhileItTurnsInto(pad(R.string.mirror_action_dismiss), notice(2))

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    @Test
    fun aTouchOnAnEntryDiesWhenAnotherTakesItsPlace() {
        show(live(action(MirrorActionToken.OPEN), content = items(0)))
        composeTestRule.onNodeWithText("Second").performTouchInput { down(center) }

        val list = items(0)
        state = live(
            action(MirrorActionToken.OPEN), renderToken = 2,
            content = list.copy(entries = list.entries.map { if (it.subject == 2) it.copy(subject = 3) else it })
        )
        composeTestRule.onNodeWithText("Second").performTouchInput { up() }

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    /** What was on the dash when the finger lifted is not what the rider had read. */
    @Test
    fun everyButtonIsDatedByTheFingerGoingDown() {
        val call = MirrorContent.Call("Alice", "1", CallStatus.ACTIVE)
        val menu = MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        val hangUp = action(MirrorActionToken.HANG_UP)
        show(live(action(MirrorActionToken.DISMISS), menu))
        fun held(node: SemanticsNodeInteraction, millis: Long) {
            node.performTouchInput { down(center) }
            Thread.sleep(millis)
            composeTestRule.mainClock.advanceTimeBy(millis)
            composeTestRule.waitForIdle()
            node.performTouchInput { up() }
            composeTestRule.waitForIdle()
            assertEquals("$intents", listOf(downAt), moments)
            moments.clear()
        }

        held(pad(R.string.mirror_action_dismiss), 300)
        held(composeTestRule.onNodeWithContentDescription(context.getString(R.string.mirror_action_open_root_menu)), 300)
        state = live(action(MirrorActionToken.OPEN), content = items(0), renderToken = 2)
        held(composeTestRule.onNodeWithText("Second"), 300)
        state = live(hangUp, content = call, renderToken = 3)
        held(composeTestRule.onNodeWithContentDescription(context.getString(R.string.riding_hold_hang_up)), HOLD_MILLIS + 200)
        assertEquals(4, intents.size)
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

    private val cancel = action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash)
    private val first = AlertRunId("first")
    private val second = AlertRunId("second")

    private fun alert(run: AlertRunId, state: CrashAlertState, renderToken: Long = 1) =
        live(cancel, renderToken = renderToken, alert = AlertSnapshot(run, state))

    private fun label(id: Int) = composeTestRule.onNodeWithText(context.getString(id))

    @Test
    fun theSystemBackLeavesNoAlert() {
        show(alert(first, CrashAlertState.Countdown(9)))

        Espresso.pressBack()

        assertEquals(emptyList<RidingModeUiIntent>(), intents)
    }

    /** The order names it, so it cannot end up acting on what comes up later. */
    @Test
    fun theSystemBackIsForWhatIsOnTheScreen() {
        val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
        show(live(back, renderToken = 5))
        Espresso.pressBack()
        assertEquals(listOf(RidingModeUiIntent.Press(FunctionId.BACK, 5, 0L)), intents)

        intents.clear()
        state = RidingModeUiState(RidingStage.DashKeepsScreen(overdue = false))
        composeTestRule.waitForIdle()
        Espresso.pressBack()
        assertEquals(listOf(RidingModeUiIntent.Close), intents)
    }

    @Test
    fun anAlertOffersOnlyTheButtonThatNamesWhatItCancels() {
        show(alert(first, CrashAlertState.Countdown(9)))

        composeTestRule.onNodeWithContentDescription(context.getString(R.string.riding_close)).assertDoesNotExist()
        pad(R.string.mirror_action_dismiss).assertDoesNotExist()
        label(R.string.riding_cancel_sos).performClick()

        assertEquals(listOf(RidingModeUiIntent.CancelAlert(first)), intents)
    }

    @Test
    fun theCountdownTickingDoesNotEatTheCancel() {
        show(alert(first, CrashAlertState.Countdown(9)))
        label(R.string.riding_cancel_sos).performTouchInput { down(center) }

        state = alert(first, CrashAlertState.Countdown(8), renderToken = 2)
        label(R.string.riding_cancel_sos).performTouchInput { up() }

        assertEquals(listOf(RidingModeUiIntent.CancelAlert(first)), intents)
    }

    @Test
    fun aTouchMeantForOneAlertDoesNotCancelTheNext() {
        for (test in listOf(true, false)) {
            val drawn = alert(first, CrashAlertState.Countdown(9, isSimulation = test))
            if (test) show(drawn) else state = drawn
            label(if (test) R.string.riding_cancel_test else R.string.riding_cancel_sos).performTouchInput { down(center) }

            state = alert(second, CrashAlertState.Countdown(9), renderToken = 2)
            label(R.string.riding_cancel_sos).performTouchInput { up() }

            assertEquals(emptyList<RidingModeUiIntent>(), intents)
        }
    }

    /** Losing the motorcycle is what a crash looks like. The alert goes on, and so does its button. */
    @Test
    fun theAlertAndItsButtonOutliveTheMotorcycle() {
        show(alert(first, CrashAlertState.Countdown(9)))
        label(R.string.riding_cancel_sos).performTouchInput { down(center) }

        state = RidingModeUiState(RidingStage.Disconnected, AlertSnapshot(first, CrashAlertState.Countdown(8)))
        label(R.string.riding_disconnected_title).assertDoesNotExist()
        label(R.string.riding_cancel_sos).performTouchInput { up() }

        assertEquals(listOf(RidingModeUiIntent.CancelAlert(first)), intents)
    }

    @Test
    fun everyStateOfTheAlertSaysWhatHappensAndOffersCancelOnlyWhileItHelps() {
        show(alert(first, CrashAlertState.Countdown(9)))
        for ((shown, words) in listOf(
            CrashAlertState.SosSending to R.string.crash_alert_sending,
            CrashAlertState.SosRetryPending to R.string.crash_alert_retrying,
            CrashAlertState.SosUnconfirmed to R.string.crash_alert_unconfirmed,
            CrashAlertState.SosFailed to R.string.crash_alert_failed,
            CrashAlertState.SosSent() to R.string.crash_alert_sent,
            CrashAlertState.SosSent(isSimulation = true) to R.string.crash_alert_sent_test
        )) {
            state = alert(first, shown)
            label(words).assertExists()
            val cancel = label(R.string.riding_cancel_sos)
            if (shown.isCancellable) cancel.assertExists() else cancel.assertDoesNotExist()
            label(R.string.riding_cancel_test).assertDoesNotExist()
        }
    }

    /** The mirror can be late in letting go of the page. It must not look like an alert again. */
    @Test
    fun thePageOfAnAlertThatIsOverIsNotDrawn() {
        show(live(cancel, lines = listOf("Crash? Cancel")).let { ui ->
            val mirror = (ui.stage as RidingStage.Live).mirror
            ui.copy(stage = RidingStage.Live(mirror.copy(page = mirror.page.copy(alertRun = first))))
        })

        composeTestRule.onNodeWithText("Crash? Cancel").assertDoesNotExist()
        pad(R.string.mirror_action_dismiss).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.riding_close)).assertExists()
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

/** The same order without its moment, which no test can guess. */
internal fun RidingModeUiIntent.undated(): RidingModeUiIntent = when (this) {
    is RidingModeUiIntent.Press -> copy(pressedAt = 0L)
    is RidingModeUiIntent.Select -> copy(pressedAt = 0L)
    else -> this
}
