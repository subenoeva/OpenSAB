package com.opensab.app.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchInstantTest {

    private val instant = TouchInstant(now = { 9_000_000L })

    @Test
    fun `a click is dated by the finger going down`() {
        instant.down(uptimeMillis = 5)

        assertEquals(5_000_000L, instant.take())
    }

    @Test
    fun `a click without a finger is made now`() {
        assertEquals(9_000_000L, instant.take())
    }

    /** A finger dragged off the button, or a click already dated, says nothing about the next one. */
    @Test
    fun `a touch dates one click at most`() {
        instant.down(uptimeMillis = 5)
        instant.released()
        assertEquals(9_000_000L, instant.take())

        instant.down(uptimeMillis = 6)
        instant.take()
        assertEquals(9_000_000L, instant.take())
    }
}
