package com.opensab.app.ui.safety

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The finger goes down and up through the root, as it does on a phone whose content changes under it. */
@RunWith(AndroidJUnit4::class)
class SosEmergencyOverlayTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val first = AlertRunId("first")
    private val second = AlertRunId("second")
    private var alert by mutableStateOf(AlertSnapshot(first, CrashAlertState.Countdown(15)))
    private var handlebarHeard by mutableStateOf(false)
    private var size by mutableStateOf(DpSize(412.dp, 892.dp))
    private var fontScale by mutableStateOf(1f)
    private val did = mutableListOf<String>()
    private lateinit var view: View

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun overlay() = composeTestRule.setContent {
        view = LocalView.current
        SosEmergencyOverlay(
            alert = alert,
            handlebarHeard = handlebarHeard,
            onCancel = { runId, isSimulation -> did += "cancel ${runId.value}" + if (isSimulation) " test" else "" },
            onDismiss = { runId -> did += "dismiss ${runId.value}" },
        )
    }

    private fun centerOf(label: Int): Offset =
        composeTestRule.onNodeWithText(text(label)).fetchSemanticsNode().boundsInRoot.center

    private fun press(label: Int = R.string.crash_alert_cancel_sos) {
        val center = centerOf(label)
        composeTestRule.onRoot().performTouchInput { down(center) }
        composeTestRule.waitForIdle()
    }

    private fun release() {
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()
    }

    /** Straight to the view: the test API sends a move before an up that is somewhere else. */
    private fun tap(from: Offset, to: Offset) {
        val start = SystemClock.uptimeMillis()
        for ((action, at, time) in listOf(
            Triple(MotionEvent.ACTION_DOWN, from, start),
            Triple(MotionEvent.ACTION_UP, to, start + 15),
        )) {
            val event = MotionEvent.obtain(start, time, action, at.x, at.y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun turnInto(runId: AlertRunId, state: CrashAlertState) {
        composeTestRule.runOnIdle { alert = AlertSnapshot(runId, state) }
        composeTestRule.waitForIdle()
    }

    @Test
    fun aTickDuringThePressDoesNotLoseIt() {
        overlay()
        press()
        turnInto(first, CrashAlertState.Countdown(14))
        release()

        assertEquals(listOf("cancel first"), did)
    }

    @Test
    fun aPressThatBeganOnAnotherAlertCancelsNothing() {
        overlay()
        press()
        turnInto(second, CrashAlertState.Countdown(15))
        release()
        assertEquals(emptyList<String>(), did)

        press()
        release()
        assertEquals(listOf("cancel second"), did)
    }

    @Test
    fun aPressReleasedOnceTheSmsIsCommittedDoesNothing() {
        overlay()
        press()
        turnInto(first, CrashAlertState.SosSending)
        release()

        assertEquals(emptyList<String>(), did)
    }

    @Test
    fun aCancelDoesNotTurnIntoADismissUnderTheFinger() {
        overlay()
        press()
        turnInto(first, CrashAlertState.SosSent())
        release()
        assertEquals(emptyList<String>(), did)

        press(R.string.crash_alert_dismiss)
        release()
        assertEquals(listOf("dismiss first"), did)
    }

    @Test
    fun theWaitForARetryCanBeCancelled() {
        alert = AlertSnapshot(first, CrashAlertState.SosRetryPending)
        overlay()
        press()
        release()

        assertEquals(listOf("cancel first"), did)
    }

    @Test
    fun aTestSaysSoAndIsCancelledAsOne() {
        alert = AlertSnapshot(first, CrashAlertState.Countdown(15, isSimulation = true))
        overlay()
        composeTestRule.onNodeWithText(text(R.string.crash_alert_title_test)).assertExists()
        press(R.string.crash_alert_cancel_test)
        release()

        assertEquals(listOf("cancel first test"), did)
    }

    @Test
    fun aSecondFingerSpoilsTheTap() {
        overlay()
        val center = centerOf(R.string.crash_alert_cancel_sos)
        composeTestRule.onRoot().performTouchInput {
            down(0, center)
            down(1, center + Offset(40f, 0f))
            up(1)
            up(0)
        }
        composeTestRule.waitForIdle()

        assertEquals(emptyList<String>(), did)
    }

    @Test
    fun aDragIsNotATapAndAShakyFingerIs() {
        overlay()
        val center = centerOf(R.string.crash_alert_cancel_sos)
        composeTestRule.onRoot().performTouchInput {
            down(center)
            moveTo(center + Offset(60.dp.toPx(), 0f))
            moveTo(center)
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(emptyList<String>(), did)

        composeTestRule.onRoot().performTouchInput {
            down(center)
            moveTo(center + Offset(20.dp.toPx(), 10.dp.toPx()))
            up()
        }
        composeTestRule.waitForIdle()
        assertEquals(listOf("cancel first"), did)
    }

    @Test
    fun aFingerLiftedOutsideTheButtonDoesNothingAndTheNextTapCancels() {
        overlay()
        val button = composeTestRule.onNode(hasClickAction()).fetchSemanticsNode().boundsInRoot
        val near = with(composeTestRule.density) { 5.dp.toPx() }
        val edges = listOf(
            button.topCenter to Offset(0f, -near),
            button.bottomCenter to Offset(0f, near),
            button.centerLeft to Offset(-near, 0f),
            button.centerRight to Offset(near, 0f),
        )
        for ((edge, outwards) in edges) {
            composeTestRule.runOnIdle { tap(from = edge - outwards, to = edge + outwards) }
            composeTestRule.runOnIdle { assertEquals("lifted at ${edge + outwards}", emptyList<String>(), did) }
        }

        composeTestRule.runOnIdle {
            tap(from = button.bottomCenter - edges[1].second, to = button.bottomCenter + edges[1].second)
            tap(from = button.center, to = button.center)
        }
        composeTestRule.runOnIdle { assertEquals(listOf("cancel first"), did) }
    }

    /** As far as a shaky hand is allowed to go, and no move in between either. */
    @Test
    fun aShakyFingerThatStaysOnTheButtonCancels() {
        overlay()
        val center = centerOf(R.string.crash_alert_cancel_sos)
        val shake = with(composeTestRule.density) { 47.dp.toPx() }
        composeTestRule.runOnIdle { tap(from = center, to = center + Offset(shake, 0f)) }

        composeTestRule.runOnIdle { assertEquals(listOf("cancel first"), did) }
    }

    @Test
    fun aScreenReaderCanCancel() {
        overlay()
        composeTestRule.onNodeWithText(text(R.string.crash_alert_cancel_sos))
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf("cancel first"), did)
    }

    @Test
    fun theHandlebarIsMentionedOnlyWhileItIsHeard() {
        overlay()
        val hint = composeTestRule.onNodeWithText(text(R.string.crash_alert_handlebar))
        hint.assertDoesNotExist()
        handlebarHeard = true
        hint.assertExists()
        turnInto(first, CrashAlertState.SosSending)
        hint.assertDoesNotExist()
    }

    /** The longest texts there are, with the seconds or without them: the button never gives way. */
    @Test
    fun theOnlyButtonIsWholeInEverySizeFontAndLongLanguage() {
        var language by mutableStateOf("en")
        composeTestRule.setContent {
            DeviceConfigurationOverride(
                // The bars of the device the test runs on are not those of the size it pretends to have.
                DeviceConfigurationOverride.WindowInsets(WindowInsetsCompat.CONSUMED) then
                    DeviceConfigurationOverride.ForcedSize(size) then
                    DeviceConfigurationOverride.FontScale(fontScale) then
                    DeviceConfigurationOverride.Locales(LocaleList(language))
            ) {
                SosEmergencyOverlay(alert, handlebarHeard = true, onCancel = { _, _ -> }, onDismiss = {})
            }
        }
        val sizes = listOf(412 to 892, 892 to 412, 360 to 640, 640 to 360, 720 to 270)
        val states = listOf(CrashAlertState.Countdown(15), CrashAlertState.SosRetryPending, CrashAlertState.SosUnconfirmed)
        for (tag in listOf("en", "es", "de")) for ((width, height) in sizes) for (scale in listOf(1f, 1.3f, 2f)) {
            for (state in states) {
                language = tag
                size = DpSize(width.dp, height.dp)
                fontScale = scale
                turnInto(first, state)
                val where = "$state in $tag at $width x $height, font $scale"
                val button = composeTestRule.onNode(hasClickAction())
                val bounds = button.getUnclippedBoundsInRoot()
                assertTrue("$where: $bounds", button.isDisplayed())
                assertTrue(
                    "$where: $bounds",
                    bounds.left >= 0.dp && bounds.top >= 0.dp && bounds.right <= width.dp && bounds.bottom <= height.dp
                )
                button.assertHeightIsAtLeast(120.dp)
            }
        }
    }
}
