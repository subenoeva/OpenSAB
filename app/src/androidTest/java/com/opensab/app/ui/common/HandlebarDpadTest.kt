package com.opensab.app.ui.common

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HandlebarDpadTest {

    private val scale = object : MotionDurationScale {
        override var scaleFactor = 1f
    }

    @get:Rule
    val composeTestRule = createComposeRule(effectContext = scale)

    private val clock get() = composeTestRule.mainClock
    private var direction by mutableStateOf<DpadDirection?>(DpadDirection.RIGHT)
    private var gesture by mutableStateOf(DpadGesture.HOLD)

    private fun show() {
        clock.autoAdvance = false
        composeTestRule.setContent { Box(Modifier.testTag("around")) { HandlebarDpad(direction, gesture, Modifier.size(96.dp)) } }
        clock.advanceTimeBy(100)
    }

    private fun picture(): Bitmap = composeTestRule.onNodeWithTag("around").captureToImage().asAndroidBitmap()

    @Test
    fun aHoldFillsItsRingAndStartsAgain() {
        show()
        clock.advanceTimeBy(1_100)
        val pressed = picture()
        clock.advanceTimeBy(1_000)
        assertFalse("the ring goes on", pressed.sameAs(picture()))
        clock.advanceTimeBy(1_700)
        val rest = picture()
        clock.advanceTimeBy(200)
        assertTrue("a pause", rest.sameAs(picture()))
    }

    @Test
    fun withLessMotionItIsAStillPictureOfItsGesture() {
        scale.scaleFactor = 0f
        show()
        val hold = picture()
        clock.advanceTimeBy(1_700)
        assertTrue(hold.sameAs(picture()))

        gesture = DpadGesture.TAP
        clock.advanceTimeBy(100)
        assertFalse("a tap is another picture", hold.sameAs(picture()))
        direction = null
        clock.advanceTimeBy(100)
        val rest = picture()
        val pictures = DpadDirection.entries.map { direction = it; clock.advanceTimeBy(100); picture() }
        assertTrue(pictures.none { it.sameAs(rest) })
        assertTrue("each key is its own", pictures.indices.all { i -> pictures.indices.all { j -> i == j || !pictures[i].sameAs(pictures[j]) } })
    }

    @Test
    fun itSaysNothingToAScreenReader() {
        show()
        val around = composeTestRule.onNodeWithTag("around").fetchSemanticsNode()
        assertEquals(0, around.children.size)
        assertFalse(SemanticsProperties.ContentDescription in around.config)
    }
}
