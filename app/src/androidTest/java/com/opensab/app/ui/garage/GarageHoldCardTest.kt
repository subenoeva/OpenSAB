package com.opensab.app.ui.garage

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.riding.countingFingers
import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The phone has its own [now], apart from the clock of the screen and its animations. */
@RunWith(AndroidJUnit4::class)
class GarageHoldCardTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun offer() = GarageView(GarageReference(), "Door", 150, GarageStatus.READY)

    private var panel by mutableStateOf(GaragePanel(offer()))
    private var sos by mutableStateOf(false)
    private var turned by mutableStateOf(false)

    /** Not the real one, which a notice of the system can take at any moment. */
    private val window = object : WindowInfo {
        override var isWindowFocused by mutableStateOf(true)
    }
    private val fingers = mutableIntStateOf(0)
    private var now = 5_000L
    private val confirmed = mutableListOf<GarageView>()
    private val chosen = mutableListOf<String>()

    private val button: SemanticsNodeInteraction
        get() = composeTestRule.onNodeWithContentDescription(context.getString(R.string.garage_hold, "Door"))

    @Before
    fun show() {
        composeTestRule.setContent {
            val configuration = android.content.res.Configuration(LocalConfiguration.current).apply {
                if (turned) orientation = 3 - orientation
            }
            CompositionLocalProvider(LocalSosShown provides sos, LocalConfiguration provides configuration, LocalWindowInfo provides window) {
                Column(Modifier.fillMaxSize().countingFingers(fingers).verticalScroll(rememberScrollState())) {
                    GarageHoldCard(panel, onChoose = { chosen += it }, onConfirm = { confirmed += it }, severalFingers = { fingers.intValue > 1 }, clock = { now })
                    Spacer(Modifier.fillMaxWidth().height(3_000.dp).testTag("below"))
                }
            }
        }
    }

    /** Lets the phone and the screen both move on. */
    private fun pass(millis: Long) {
        now += millis
        composeTestRule.mainClock.advanceTimeBy(millis + 100)
    }

    private fun press() = button.performTouchInput { down(center) }
    private fun lift() = button.performTouchInput { up() }

    @Test
    fun aHoldSendsWhatWasOnScreenOnceHoweverLongItLasts() {
        composeTestRule.mainClock.autoAdvance = false
        button.assertHeightIsAtLeast(96.dp)
        press()
        pass(999)
        assertTrue(confirmed.isEmpty())
        pass(1)
        assertSame(panel.offer, confirmed.single())
        pass(5_000)
        lift()
        pass(300)
        assertEquals(1, confirmed.size)
    }

    @Test
    fun aTapOrLettingGoEarlySendsNothing() {
        composeTestRule.mainClock.autoAdvance = false
        press()
        lift()
        press()
        pass(600)
        lift()
        pass(1_200)
        assertTrue(confirmed.isEmpty())
    }

    /** Each one while the finger stays down, and none of them picks the hold up again. */
    private fun cancelledBy(change: () -> Unit) {
        composeTestRule.mainClock.autoAdvance = false
        press()
        pass(300)
        change()
        pass(1_500)
        assertTrue(confirmed.isEmpty())
    }

    @Test
    fun slidingOffCancels() = cancelledBy { button.performTouchInput { moveTo(Offset(centerX, bottom + 40f)) } }

    @Test
    fun aFingerThatScrollsCancels() =
        cancelledBy { button.performTouchInput { repeat(6) { moveBy(Offset(0f, -10f)) } } }

    @Test
    fun aSecondFingerAnywhereCancels() = cancelledBy {
        composeTestRule.onNodeWithTag("below").performTouchInput {
            down(1, Offset(centerX, 40f))
            up(1)
        }
    }

    @Test
    fun anAlertCancels() = cancelledBy { sos = true; pass(1); sos = false }

    @Test
    fun anotherWindowOnTopCancels() =
        cancelledBy { window.isWindowFocused = false; pass(1); window.isWindowFocused = true }

    @Test
    fun turningThePhoneCancels() = cancelledBy { turned = true }

    @Test
    fun anotherOfferWithTheSameNameCancels() = cancelledBy { panel = GaragePanel(offer()) }

    @Test
    fun anOfferThatExpiresCancels() = cancelledBy { panel = GaragePanel(offer = null) }

    @Test
    fun aScreenReaderConfirmsInTwoStepsForTheSameOffer() {
        button.performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(confirmed.isEmpty())
        val confirm = context.getString(R.string.garage_confirm, "Door")
        composeTestRule.onNodeWithContentDescription(confirm).assertExists()

        panel = GaragePanel(offer())
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription(confirm).assertDoesNotExist()

        button.performSemanticsAction(SemanticsActions.OnClick)
        composeTestRule.onNodeWithContentDescription(confirm).performSemanticsAction(SemanticsActions.OnClick)
        composeTestRule.waitForIdle()
        assertSame(panel.offer, confirmed.single())
    }

    @Test
    fun anActionIsPickedByNameBeforeThereIsAnythingToHold() {
        panel = GaragePanel(choices = listOf(GarageChoice("a", "Door", null, false), GarageChoice("b", "Street", null, false)))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(context.getString(R.string.garage_choose)).assertExists()
        button.assertDoesNotExist()
        composeTestRule.onNodeWithText("Street").performClick()
        assertEquals(listOf("b"), chosen)
    }

    @Test
    fun itSaysTheRiderHasToLookAtTheDoor() {
        panel = GaragePanel(feedback = GarageFeedback("Door", GarageOutcome.UNCERTAIN))
        composeTestRule.waitForIdle()
        val words = context.getString(R.string.garage_outcome, "Door", context.getString(R.string.garage_outcome_uncertain))
        composeTestRule.onNodeWithText(words).assertExists()
    }
}
