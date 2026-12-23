package com.opensab.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DpadFrameTest {

    private fun frames(gesture: DpadGesture) = (0..DpadFrame.CYCLE_MILLIS step 16).map { DpadFrame.at(gesture, it.toFloat()) }

    /** It is not a tap: the key stays down until the ring is full, and a while longer. */
    @Test
    fun aHoldKeepsTheKeyDownWhileTheRingFills() {
        val filling = frames(DpadGesture.HOLD).filter { it.ring > 0f && it.ring < 1f }
        assertTrue(filling.size * 16 >= 1_900)
        assertTrue(filling.all { it.pressed == 1f })
        assertEquals("only up", filling.map { it.ring }.sorted(), filling.map { it.ring })
        assertTrue("full before it is let go", frames(DpadGesture.HOLD).any { it.ring == 1f && it.pressed == 1f })
    }

    @Test
    fun aTapIsShortAndFillsNothing() {
        val taps = frames(DpadGesture.TAP)
        assertTrue(taps.any { it.pressed == 1f })
        assertTrue(taps.count { it.pressed == 1f } * 16 < 300)
        assertTrue(taps.all { it.ring == 0f })
    }

    /** With a pause between one time and the next, and no jump anywhere that would look like a flicker. */
    @Test
    fun itStartsAndEndsAtRestAndNeverFlickers() {
        for (gesture in DpadGesture.entries) {
            val all = frames(gesture)
            for (frame in listOf(all.first(), all.last())) assertEquals("$gesture", 0f, frame.pressed, 0f)
            assertTrue("$gesture has a pause", all.count { it.pressed == 0f } * 16 > 900)
            assertTrue("$gesture", all.zipWithNext().all { (a, b) -> abs(a.pressed - b.pressed) < 0.2f })
        }
    }

    @Test
    fun withoutMovingEachGestureStillLooksLikeItself() {
        val hold = DpadFrame.halfway(DpadGesture.HOLD)
        assertEquals(1f, hold.pressed)
        assertEquals(0.5f, hold.ring)
        assertNotEquals(hold, DpadFrame.halfway(DpadGesture.TAP))
    }
}
