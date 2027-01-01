package com.opensab.app.ui.riding

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Whether every button is there, big enough and within reach, in the sizes a phone comes in. */
@RunWith(AndroidJUnit4::class)
class RidingMenuScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val intents = mutableListOf<RidingMenuUiIntent>()
    private var state by mutableStateOf(RidingMenuUiState())
    private var size by mutableStateOf(portrait)
    private var fontScale by mutableStateOf(1f)

    private fun show(initial: RidingMenuUiState) {
        state = initial
        composeTestRule.setContent {
            DeviceConfigurationOverride(
                // The bars of the device the test runs on are not those of the size it pretends to have.
                DeviceConfigurationOverride.WindowInsets(WindowInsetsCompat.CONSUMED) then
                    DeviceConfigurationOverride.ForcedSize(size) then
                    DeviceConfigurationOverride.FontScale(fontScale)
            ) {
                RidingMenuScreen(state = state, onIntent = { intents += it.undated() }, onRequestHandover = {}, options = { Box(Modifier.size(64.dp).testTag("options")) })
            }
        }
    }

    private val up = MirrorAction(MirrorActionToken.VOLUME_UP, FunctionId.PREVIOUS, MirrorSlot.UP)
    private val down = MirrorAction(MirrorActionToken.VOLUME_DOWN, FunctionId.NEXT, MirrorSlot.DOWN)
    private val mute = MirrorAction(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.LEFT)
    private val menu = MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
    private val accept = MirrorAction(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY)
    private val reject = MirrorAction(MirrorActionToken.REJECT_CALL, FunctionId.BACK, MirrorSlot.LEFT)
    private val goBack = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
    private val hangUp = MirrorAction(MirrorActionToken.HANG_UP, FunctionId.SELECT, MirrorSlot.PRIMARY)

    private fun live(content: MirrorContent, vararg actions: MirrorAction, renderToken: Long = 1) = RidingMenuUiState(
        RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage("Page", "Title", emptyList(), ColorId.ORANGE, actions.toList(), content),
                trail = listOf("RootMenu", "Page"),
                delivery = MirrorDelivery.Confirmed,
                renderToken = renderToken
            )
        )
    )

    private fun music(volume: Boolean = true) = live(
        MirrorContent.Music("Highway to Hell", "AC/DC", "Highway to Hell", playing = true),
        MirrorAction(MirrorActionToken.PAUSE, FunctionId.BACK, MirrorSlot.PRIMARY),
        MirrorAction(MirrorActionToken.NEXT_TRACK, FunctionId.SELECT, MirrorSlot.RIGHT),
        up.copy(enabled = volume), down.copy(enabled = volume), mute, menu
    )

    private fun ringing() = live(MirrorContent.Call("Alice", "1", CallStatus.RINGING), reject, accept, up, down, mute, menu)

    private fun active() = live(
        MirrorContent.Call("Alice", "1", CallStatus.ACTIVE),
        goBack, hangUp, up, down, mute, menu, renderToken = 2
    )

    private fun text(id: Int) = context.getString(id)
    private fun button(label: Int) = composeTestRule.onNodeWithContentDescription(context.getString(R.string.cd_mirror_action, text(label)))
    private fun hold(label: Int) = composeTestRule.onNodeWithContentDescription(text(label))

    private fun waitOutAHold() {
        Thread.sleep(HOLD_MILLIS + 200)
        composeTestRule.mainClock.advanceTimeBy(HOLD_MILLIS + 200)
    }

    @Test
    fun musicHasEveryButtonInSightAtFullSize() {
        show(music())
        for ((width, height, scale) in listOf(
            Triple(412, 892, 1f), Triple(892, 412, 1f), Triple(720, 270, 1f), Triple(360, 640, 1f), Triple(412, 892, 2f)
        )) {
            size = DpSize(width.dp, height.dp)
            fontScale = scale
            for (label in listOf(
                R.string.mirror_action_pause, R.string.mirror_action_next_track, R.string.mirror_action_volume_down,
                R.string.mirror_action_volume_mute, R.string.mirror_action_volume_up
            )) {
                val node = button(label)
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue("${text(label)} at $width x $height, font $scale: $bounds", node.isDisplayed())
                node.assertHeightIsAtLeast(64.dp).assertWidthIsAtLeast(64.dp)
            }
            composeTestRule.onNodeWithTag("options").assertIsDisplayed()
        }
    }

    @Test
    fun theVolumeMovesToItsOwnPageWhenThereIsNoRoomForIt() {
        size = DpSize(640.dp, 150.dp)
        show(music())
        button(R.string.mirror_action_volume_up).assertDoesNotExist()

        val volume = composeTestRule.onNodeWithContentDescription(text(R.string.riding_volume))
        while (!volume.isDisplayed()) composeTestRule.onNodeWithContentDescription(text(R.string.riding_more)).performClick()
        volume.performClick()
        button(R.string.mirror_action_volume_up).performClick()
        composeTestRule.onNodeWithContentDescription(text(R.string.riding_back)).performClick()
        button(R.string.mirror_action_pause).assertIsDisplayed()

        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.PREVIOUS, 1, 0L)), intents)
    }

    @Test
    fun volumeKeysThatDoNothingAreNotDrawn() {
        show(music(volume = false))

        composeTestRule.onNodeWithContentDescription(
            context.getString(R.string.cd_mirror_action_disabled, text(R.string.mirror_action_volume_up))
        ).assertDoesNotExist()
        button(R.string.mirror_action_volume_mute).assertIsDisplayed()
    }

    @Test
    fun answeringIsATapAndRejectingIsNot() {
        show(ringing())
        hold(R.string.riding_hold_reject).assertHeightIsAtLeast(96.dp).performTouchInput { down(center); up() }
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)

        button(R.string.mirror_action_accept_call).assertHeightIsAtLeast(96.dp).performClick()
        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.SELECT, 1, 0L)), intents)
    }

    @Test
    fun holdingRejects() {
        show(ringing())
        hold(R.string.riding_hold_reject).performTouchInput { down(center) }
        waitOutAHold()

        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.BACK, 1, 0L)), intents)
    }

    @Test
    fun anAnswerThatDidNotGetThroughIsToldAndCanBeTriedAgain() {
        show(live(MirrorContent.Call("Alice", "1", CallStatus.RINGING, answerFailed = true), reject, accept, menu))

        composeTestRule.onNodeWithText(text(R.string.riding_call_answer_failed)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.riding_call_ringing)).assertDoesNotExist()
        button(R.string.mirror_action_accept_call).performClick()
        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.SELECT, 1, 0L)), intents)
    }

    @Test
    fun aCallThatCouldNotBeEndedIsTold() {
        show(live(MirrorContent.Call("Alice", "1", CallStatus.ACTIVE, endFailed = true), reject, menu))

        composeTestRule.onNodeWithText(text(R.string.riding_call_end_failed)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.riding_call_active)).assertDoesNotExist()
    }

    /** The button that hangs up takes the place of the one that answered, under the same finger. */
    @Test
    fun aFingerStillDownOnAnswerWhenTheCallStartsHangsNothingUp() {
        show(ringing())
        button(R.string.mirror_action_accept_call).performTouchInput { down(center) }
        state = active()
        composeTestRule.waitForIdle()
        waitOutAHold()
        hold(R.string.riding_hold_hang_up).performTouchInput { up() }

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** What is there by then is the way back, so whoever wants the call over holds the other button. */
    @Test
    fun holdingRejectIsDroppedWhenTheCallIsAnsweredMeanwhile() {
        show(ringing())
        hold(R.string.riding_hold_reject).performTouchInput { down(center) }
        state = active()
        composeTestRule.waitForIdle()
        waitOutAHold()

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    @Test
    fun turningThePhoneDropsTheHold() {
        show(active())
        hold(R.string.riding_hold_hang_up).performTouchInput { down(center) }
        size = DpSize(892.dp, 412.dp)
        composeTestRule.waitForIdle()
        waitOutAHold()

        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
    }

    /** Asking from the phone is not always enough, and the motorcycle has a way in of its own. */
    @Test
    fun whileTheDashKeepsItsScreenItAlsoSaysTheWayInFromTheHandlebar() {
        val keeps = listOf(
            RidingStage.DashKeepsScreen(overdue = false), RidingStage.DashKeepsScreen(overdue = true),
            RidingStage.DashKeepsScreen(overdue = false, refused = true), RidingStage.DashKeepsScreen(overdue = false, unanswered = true),
        )
        show(RidingMenuUiState(keeps.first()))
        val hint = composeTestRule.onNodeWithText(text(R.string.riding_dash_from_handlebar))
        val ask = composeTestRule.onNodeWithText(text(R.string.mirror_state_request_handover))
        for ((width, height, scale) in listOf(Triple(412, 700, 1f), Triple(720, 340, 1f), Triple(360, 560, 1f), Triple(412, 700, 2f), Triple(720, 340, 2f))) {
            size = DpSize(width.dp, height.dp)
            fontScale = scale
            for (stage in keeps + RidingStage.WaitingForDash) {
                val here = "$stage at $width x $height, font $scale"
                state = RidingMenuUiState(stage)
                composeTestRule.waitForIdle()
                if (stage != RidingStage.WaitingForDash) {
                    val button = ask.assertIsDisplayed().assertHeightIsAtLeast(92.dp).getUnclippedBoundsInRoot()
                    assertTrue("$here: $button", button.bottom <= height.dp)
                }
                if (scale > 1f && width > height) hint.performScrollTo()
                assertTrue(here, hint.isDisplayed())
            }
        }
        state = RidingMenuUiState(RidingStage.Connecting)
        hint.assertDoesNotExist()
    }

    @Test
    fun aRingingCallHasNoWayToTheMenu() {
        show(ringing())
        composeTestRule.onNodeWithContentDescription(text(R.string.mirror_action_open_root_menu)).assertDoesNotExist()
    }

    @Test
    fun aLiveCallHasAWayToTheMenu() {
        show(active())
        composeTestRule.onNodeWithContentDescription(text(R.string.mirror_action_open_root_menu)).assertIsDisplayed().performClick()

        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.MENU, 2, 0L)), intents)
    }

    @Test
    fun aLongListTurnsByPagesWithoutMovingTheCursor() {
        size = DpSize(412.dp, 640.dp)
        show(live(MirrorContent.Items(List(12) { MirrorItem("Entry $it", accent = ColorId.BLUE, subject = it) }, 0), menu))
        composeTestRule.onNodeWithContentDescription(text(R.string.riding_list_previous)).assertIsNotEnabled()
        composeTestRule.onNodeWithText("Entry 11").assertDoesNotExist()

        repeat(6) {
            if (composeTestRule.onAllNodesWithText("Entry 11").fetchSemanticsNodes().isEmpty()) {
                composeTestRule.onNodeWithContentDescription(text(R.string.riding_list_next)).performClick()
            }
        }
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)
        composeTestRule.onNodeWithText("Entry 11").performClick()

        assertEquals(listOf(RidingMenuUiIntent.Select(11, 1, 0L)), intents)
    }

    /** The list is turned with the thumb, and the button that sends stays under the other one. */
    @Test
    fun aReplyOutOfSightCannotBeSent() {
        val send = MirrorAction(MirrorActionToken.SEND_MESSAGE, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = "Yes")
        val replies = MirrorContent.Items(
            listOf("Yes", "No", "Later", "Maybe").map { MirrorItem(it, accent = ColorId.BLUE, subject = it) }, 0
        )
        size = DpSize(412.dp, 460.dp)
        show(live(replies, send, menu))
        button(R.string.mirror_action_send_message).assertIsEnabled()

        composeTestRule.onNodeWithContentDescription(text(R.string.riding_list_next)).performClick()
        composeTestRule.onNodeWithText("Yes").assertDoesNotExist()
        button(R.string.mirror_action_send_message).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(
            context.getString(R.string.cd_mirror_action_disabled, text(R.string.mirror_action_send_message))
        ).assertIsNotEnabled().performTouchInput { down(center); up() }
        assertEquals(emptyList<RidingMenuUiIntent>(), intents)

        composeTestRule.onNodeWithContentDescription(text(R.string.riding_list_previous)).performClick()
        composeTestRule.onNodeWithText("Yes").assertIsDisplayed()
        button(R.string.mirror_action_send_message).performClick()
        assertEquals(listOf(RidingMenuUiIntent.Press(FunctionId.SELECT, 1, 0L)), intents)
    }

    /** A route starting changes what Navigation opens, and that is no reason to move the list. */
    @Test
    fun theListStaysTurnedWhenAnEntryOpensSomethingElse() {
        val list = MirrorContent.Items(
            List(12) { MirrorItem("Entry $it", accent = ColorId.BLUE, subject = it to "menu") }, 0
        )
        show(live(list, menu))
        composeTestRule.onNodeWithContentDescription(text(R.string.riding_list_next)).performClick()
        composeTestRule.onNodeWithText("Entry 0").assertDoesNotExist()

        state = live(list.copy(entries = list.entries.map { it.copy(subject = it.title to "live") }), menu)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Entry 0").assertDoesNotExist()
    }

    private companion object {
        val portrait = DpSize(412.dp, 892.dp)
    }
}
