package com.opensab.app.ui.riding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafeHoldButtonTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var held = 0
    private var interrupted by mutableStateOf(false)
    private var present by mutableStateOf(true)
    private var about by mutableStateOf("Ana")

    private val button get() = composeTestRule.onNodeWithContentDescription(HOLD)

    @Before
    fun show() {
        composeTestRule.setContent {
            Box(Modifier.fillMaxSize()) {
                if (present) {
                    SafeHoldButton(
                        label = HOLD,
                        confirmLabel = CONFIRM,
                        icon = Icons.Filled.CallEnd,
                        color = Color.Red,
                        onHeld = { _, _ -> held++ },
                        modifier = Modifier.size(240.dp, 96.dp),
                        about = about,
                        interrupted = { interrupted },
                        clock = { composeTestRule.mainClock.currentTime }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.autoAdvance = false
    }

    private fun elapse(millis: Long) = composeTestRule.mainClock.advanceTimeBy(millis, ignoreFrameDuration = true)

    @Test
    fun actsAt600MillisecondsAndNotBefore() {
        button.performTouchInput { down(center) }
        elapse(599)
        assertEquals(0, held)
        elapse(1)
        assertEquals(1, held)
    }

    @Test
    fun actsOncePerTouchAndNeedsANewOneToActAgain() {
        button.performTouchInput { down(center) }
        elapse(3_000)
        assertEquals(1, held)

        button.performTouchInput { up() }
        button.performTouchInput { down(center) }
        elapse(600)
        assertEquals(2, held)
    }

    @Test
    fun aTapDoesNothing() {
        button.performTouchInput { down(center) }
        elapse(200)
        button.performTouchInput { up() }
        elapse(1_000)
        assertEquals(0, held)
    }

    @Test
    fun slidingOffStartsAllOver() {
        button.performTouchInput { down(center) }
        elapse(300)
        button.performTouchInput { moveTo(Offset(centerX, bottom + 40f)) }
        button.performTouchInput { moveTo(center) }
        elapse(1_000)
        assertEquals(0, held)
    }

    @Test
    fun aSecondFingerOnTheButtonCancels() {
        button.performTouchInput { down(0, center) }
        elapse(300)
        button.performTouchInput { down(1, centerLeft + Offset(20f, 0f)) }
        elapse(1_000)
        assertEquals(0, held)
    }

    @Test
    fun anInterruptionElsewhereCancels() {
        button.performTouchInput { down(center) }
        elapse(300)
        interrupted = true
        elapse(1_000)
        interrupted = false
        elapse(1_000)
        assertEquals(0, held)
    }

    @Test
    fun aButtonThatIsGoneDoesNotAct() {
        button.performTouchInput { down(center) }
        elapse(300)
        present = false
        elapse(1_000)
        assertEquals(0, held)
    }

    @Test
    fun aScreenReaderConfirmsInTwoSteps() {
        button.performSemanticsAction(SemanticsActions.OnClick)
        elapse(100)
        assertEquals(0, held)
        composeTestRule.onNodeWithContentDescription(CONFIRM).performSemanticsAction(SemanticsActions.OnClick)
        elapse(100)
        assertEquals(1, held)
    }

    /** Another call came in between: the second step would confirm something nobody asked about. */
    @Test
    fun theSecondStepHasToBeForTheSameThingAsTheFirst() {
        button.performSemanticsAction(SemanticsActions.OnClick)
        elapse(100)
        about = "Luis"
        elapse(100)
        button.performSemanticsAction(SemanticsActions.OnClick)
        elapse(100)
        assertEquals(0, held)
    }

    @Test
    fun theFirstStepExpires() {
        button.performSemanticsAction(SemanticsActions.OnClick)
        elapse(5_100)
        button.performSemanticsAction(SemanticsActions.OnClick)
        elapse(100)
        assertEquals(0, held)
    }

    private companion object {
        const val HOLD = "Hold to hang up"
        const val CONFIRM = "Tap again to hang up"
    }
}
