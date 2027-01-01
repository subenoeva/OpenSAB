package com.opensab.app.ui.riding

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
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
import com.opensab.app.ui.garage.RidingGarage
import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView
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
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpFunction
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

    private val intents = mutableListOf<RidingMenuUiIntent>()
    private var state by mutableStateOf(RidingMenuUiState())

    /** When the finger went down, and the moments the orders say they were made. */
    private var downAt = 0L
    private val moments = mutableListOf<Long>()

    private fun record(intent: RidingMenuUiIntent) {
        when (intent) {
            is RidingMenuUiIntent.Press -> moments += intent.pressedAt
            is RidingMenuUiIntent.Select -> moments += intent.pressedAt
            else -> Unit
        }
        intents += intent.undated()
    }

    private fun show(initial: RidingMenuUiState) {
        state = initial
        composeTestRule.setContent {
            Box(Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes
                            .firstOrNull { it.changedToDown() }?.let { downAt = it.uptimeMillis * 1_000_000 }
                    }
                }
            }) { RidingMenuScreen(state = state, onIntent = ::record, onRequestHandover = {}, options = { Text("The bar") }) }
        }
    }

    private fun live(
        vararg actions: MirrorAction,
        lines: List<String> = listOf("Line"),
        content: MirrorContent = MirrorContent.Lines,
        renderToken: Long = 1,
        alertRun: AlertRunId? = null,
        mount: Any = "page"
    ) = RidingMenuUiState(
        RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage("Page", "Title", lines, ColorId.BLUE, actions.toList(), content, alertRun),
                trail = listOf("RootMenu", "Page"),
                delivery = MirrorDelivery.Confirmed,
                renderToken = renderToken,
                mount = mount
            )
        )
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

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    @Test
    fun aTouchSurvivesARedrawOfTheSameThing() {
        show(live(action(MirrorActionToken.OPEN)))
        pad(R.string.mirror_action_open).performTouchInput { down(center) }

        state = live(action(MirrorActionToken.OPEN), renderToken = 2)
        pad(R.string.mirror_action_open).performTouchInput { up() }

        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.SELECT, 2, 0L)), intents)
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

            assertEquals(emptyList<RidingMenuUiIntent>(), intents)
        }
    }

    /** Finger down on [button], then each of [next] in turn, then finger up once [heldMillis] more have passed. */
    private fun touchWhileItTurnsInto(
        button: SemanticsNodeInteraction,
        vararg next: RidingMenuUiState,
        heldMillis: Long = 0
    ) {
        val at = button.fetchSemanticsNode().boundsInRoot.center
        composeTestRule.onRoot().performTouchInput { down(at) }
        for (drawing in next) {
            composeTestRule.runOnIdle { state = drawing }
            composeTestRule.waitForIdle()
        }
        if (heldMillis > 0) {
            Thread.sleep(heldMillis)
            composeTestRule.mainClock.advanceTimeBy(heldMillis)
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

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    @Test
    fun losingTheScreenVoidsTheTouchEvenIfItComesBack() {
        val page = live(action(MirrorActionToken.OPEN))
        show(page)

        touchWhileItTurnsInto(
            pad(R.string.mirror_action_open), RidingMenuUiState(RidingStage.DashKeepsScreen(overdue = false)), page
        )

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    @Test
    fun aNoticeInThePlaceOfAnotherDoesNotTakeItsTouch() {
        fun notice(subject: Long): RidingMenuUiState {
            val page = (live(action(MirrorActionToken.OPEN), renderToken = subject).stage as RidingStage.Live).mirror
            val dismiss = MirrorAction(MirrorActionToken.DISMISS, FunctionId.BACK, MirrorSlot.LEFT, subject = subject)
            val popUp = MirrorPopUp("notice", "Notice", PopUpFunction.VOICE_INPUT, listOf(dismiss))
            return RidingMenuUiState(RidingStage.Live(page.copy(popUp = popUp)))
        }
        show(notice(1))

        touchWhileItTurnsInto(pad(R.string.mirror_action_dismiss), notice(2))

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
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

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** The way back from Ana is in the place where Luis is turned down. */
    @Test
    fun aFingerOnTheWayBackDoesNotTurnDownTheCallThatComesIn() {
        fun talkingTo(subject: String, renderToken: Long) = live(
            MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT, subject = subject),
            MirrorAction(MirrorActionToken.HANG_UP, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = subject),
            content = MirrorContent.Call(subject, "1", CallStatus.ACTIVE), renderToken = renderToken
        )
        val luisRings = live(
            MirrorAction(MirrorActionToken.REJECT_CALL, FunctionId.BACK, MirrorSlot.LEFT, subject = "Luis"),
            MirrorAction(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = "Luis"),
            content = MirrorContent.Call("Luis", "2", CallStatus.RINGING), renderToken = 2
        )
        val ana = talkingTo("Ana", renderToken = 1)
        show(ana)
        for (next in listOf(luisRings, talkingTo("Marta", renderToken = 2))) {
            for (heldMillis in listOf(0L, HOLD_MILLIS + 200)) {
                composeTestRule.runOnIdle { state = ana }
                composeTestRule.waitForIdle()
                touchWhileItTurnsInto(pad(R.string.mirror_action_go_back), next, heldMillis = heldMillis)
                assertEquals("$heldMillis ms", emptyList<RidingMenuUiIntent>(), intents)
            }
        }

        composeTestRule.runOnIdle { state = ana }
        composeTestRule.waitForIdle()
        touchWhileItTurnsInto(pad(R.string.mirror_action_go_back), talkingTo("Ana", renderToken = 2))
        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.BACK, 2, 0L)), intents)
    }

    /** The engine tells whether that call is still on. */
    @Test
    fun aHoldThatBeganOnACallIsForThatOneWhenAnotherComesIn() {
        val hangUp = MirrorAction(MirrorActionToken.HANG_UP, FunctionId.BACK, MirrorSlot.LEFT, subject = "Ana")
        val luis = arrayOf(
            hangUp.copy(token = MirrorActionToken.REJECT_CALL, subject = "Luis"),
            MirrorAction(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = "Luis")
        )
        show(live(hangUp, content = MirrorContent.Call("Ana", "1", CallStatus.ACTIVE)))
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.riding_hold_hang_up)).performTouchInput { down(center) }

        state = live(*luis, content = MirrorContent.Call("Luis", "2", CallStatus.RINGING), renderToken = 2)
        composeTestRule.waitForIdle()
        Thread.sleep(HOLD_MILLIS + 200)
        composeTestRule.mainClock.advanceTimeBy(HOLD_MILLIS + 200)
        composeTestRule.waitForIdle()

        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.BACK, 1, 0L)), intents)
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

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** The second tap lands on what the first one opened, and says so by its token. */
    @Test
    fun twoQuickTapsNameTheFrameEachOneSaw() {
        show(live(action(MirrorActionToken.OPEN)))
        pad(R.string.mirror_action_open).performClick()
        pad(R.string.mirror_action_open).performClick()
        state = live(action(MirrorActionToken.OPEN), renderToken = 2)
        pad(R.string.mirror_action_open).performClick()

        assertEquals(listOf(1L, 1L, 2L), intents.map { (it as RidingMenuUiIntent.Press).renderToken })
    }

    @Test
    fun theSystemBackLeavesNoAlert() {
        show(live(action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash), alertRun = AlertRunId("run")))

        Espresso.pressBack()

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** The order names it, so it cannot end up acting on what comes up later. */
    @Test
    fun theSystemBackIsForWhatIsOnTheScreen() {
        val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
        show(live(back, renderToken = 5))
        Espresso.pressBack()
        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.BACK, 5, 0L)), intents)

    }

    /** The menu has nothing to leave there, so the gesture is whatever it is in the app. */
    @Test
    fun atTheRootOfTheMenuTheSystemBackIsTheApps() {
        var app = 0
        composeTestRule.setContent {
            BackHandler { app++ }
            RidingMenuScreen(state = state, onIntent = ::record, onRequestHandover = {})
        }
        val root = (live(content = items(0)).stage as RidingStage.Live).mirror.copy(trail = listOf("RootMenu"))
        for (stage in listOf(RidingStage.Live(root), RidingStage.DashKeepsScreen(overdue = false))) {
            state = RidingMenuUiState(stage)
            composeTestRule.waitForIdle()
            Espresso.pressBack()
        }
        composeTestRule.waitForIdle()
        assertEquals(2, app)
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** The mirror can be late in letting go of the page. It must not look like an alert again. */
    @Test
    fun thePageOfAnAlertThatIsOverIsNotDrawn() {
        val cancel = action(MirrorActionToken.DISMISS, MirrorPurpose.CancelCrash)
        show(live(cancel, lines = listOf("Cancel?"), alertRun = AlertRunId("run")))

        composeTestRule.onNodeWithText("Cancel?").assertDoesNotExist()
        pad(R.string.mirror_action_dismiss).assertDoesNotExist()
        composeTestRule.onNodeWithText("The bar").assertExists()
    }

    @Test
    fun aDoorIsHeldOnlyWhileItsOfferIsTheOneOnThePage() {
        val offer = GarageView(GarageReference(), "Door", null, GarageStatus.READY)
        val garage = action(MirrorActionToken.OPEN, MirrorPurpose.TriggerGarage(offer.reference))
        show(live(garage).copy(garage = RidingGarage(offer)))
        val label = context.getString(R.string.garage_hold, "Door")

        composeTestRule.onNodeWithContentDescription(label).performTouchInput { down(center); advanceEventTime(300); up() }
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)

        state = state.copy(garage = RidingGarage(offer.copy(reference = GarageReference())))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription(label).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.riding_garage_handlebar)).assertExists()
    }

    @Test
    fun aDoorHasNoButtonAndSendsTheRiderToTheHandlebar() {
        val garage = action(MirrorActionToken.OPEN, MirrorPurpose.TriggerGarage(com.opensab.cluster.garage.GarageReference()))
        show(live(garage))

        pad(R.string.mirror_action_open).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.riding_garage_handlebar)).assertExists()

        state = live(garage, content = items(0))
        composeTestRule.onNode(hasText("First") and hasClickAction()).assertIsNotEnabled()
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }
}

/** The same order without its moment, which no test can guess. */
internal fun RidingMenuUiIntent.undated(): RidingMenuUiIntent = when (this) {
    is RidingMenuUiIntent.Press -> copy(pressedAt = 0L)
    is RidingMenuUiIntent.Select -> copy(pressedAt = 0L)
    else -> this
}
