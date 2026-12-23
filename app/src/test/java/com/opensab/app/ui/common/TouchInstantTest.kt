package com.opensab.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchInstantTest {

    private var now = 9_000_000L
    private val instant = TouchInstant(now = { now })

    @Test
    fun `a click is dated by the finger going down`() {
        instant.fingerEvent(downUptimeMillis = 5)

        assertEquals(5_000_000L, instant.ofThisClick())
    }

    @Test
    fun `a click without a finger is made now`() {
        assertEquals(9_000_000L, instant.ofThisClick())
    }

    /** TalkBack or a keyboard clicks the button while a finger still rests on it. */
    @Test
    fun `a click without a pointer neither uses nor spends the finger still down`() {
        instant.fingerEvent(downUptimeMillis = 5)
        instant.fingerEventHandled()

        assertEquals(9_000_000L, instant.ofThisClick())
        instant.keyReleased(downUptimeMillis = 7)
        assertEquals(7_000_000L, instant.ofThisClick())

        now = 20_000_000L
        instant.fingerEvent(downUptimeMillis = 5)
        assertEquals(5_000_000L, instant.ofThisClick())
    }

    /** A finger dragged off the button, or a key already dated, says nothing about the next one. */
    @Test
    fun `a finger or a key dates its own click only`() {
        instant.fingerEvent(downUptimeMillis = 5)
        instant.fingerEventHandled()
        assertEquals(9_000_000L, instant.ofThisClick())

        instant.keyReleased(downUptimeMillis = 6)
        instant.ofThisClick()
        assertEquals(9_000_000L, instant.ofThisClick())
    }

    @Test
    fun `a click is about what the button drew when the finger went down`() {
        instant.drawing = 1L
        instant.fingerDown()
        instant.drawing = 2L
        instant.fingerEvent(downUptimeMillis = 5)
        assertEquals(1L, instant.drawingOfThisClick())

        instant.fingerEventHandled()
        assertEquals("One of TalkBack's meanwhile is about what is there now", 2L, instant.drawingOfThisClick())
    }

    @Test
    fun `a click from a key is about what the button drew when the key went down`() {
        instant.drawing = 1L
        instant.keyPressed()
        instant.drawing = 2L
        instant.keyReleased(downUptimeMillis = 7)

        assertEquals(1L, instant.drawingOfThisClick())
        assertEquals(7_000_000L, instant.ofThisClick())
        assertEquals("And the next one is not", 2L, instant.drawingOfThisClick())
    }
}
