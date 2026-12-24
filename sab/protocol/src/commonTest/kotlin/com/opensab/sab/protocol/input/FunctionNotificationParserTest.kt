package com.opensab.sab.protocol.input

import com.opensab.sab.protocol.assignment.FunctionId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class FunctionNotificationParserTest {

    @Test
    fun parseButton1To8ReturnsButtonPressedEvent() {
        val buttonMap = mapOf(
            1 to FunctionId.PREVIOUS,
            2 to FunctionId.NEXT,
            3 to FunctionId.BACK,
            4 to FunctionId.SELECT,
            5 to FunctionId.VOLUME_UP,
            6 to FunctionId.VOLUME_DOWN,
            7 to FunctionId.VOLUME_MUTE,
            8 to FunctionId.MENU
        )

        for ((code, expectedFunc) in buttonMap) {
            val event = FunctionNotificationParser.parse(byteArrayOf(code.toByte()))
            assertNotNull(event, "Expected non-null event for code $code")
            assertTrue(event is HandlebarEvent.ButtonPressed)
            assertEquals(expectedFunc, event.functionId)
        }
    }

    @Test
    fun parseMode9And10ReturnsModeChangedEvent() {
        val sabEvent = FunctionNotificationParser.parse(byteArrayOf(0x09))
        assertNotNull(sabEvent)
        assertTrue(sabEvent is HandlebarEvent.ModeChanged)
        assertEquals(DashboardMode.SAB_MODE, sabEvent.mode)

        val huEvent = FunctionNotificationParser.parse(byteArrayOf(0x0A))
        assertNotNull(huEvent)
        assertTrue(huEvent is HandlebarEvent.ModeChanged)
        assertEquals(DashboardMode.HU_MODE, huEvent.mode)
    }

    @Test
    fun parseInvalidOrEmptyPayloadReturnsNull() {
        assertNull(FunctionNotificationParser.parse(null))
        assertNull(FunctionNotificationParser.parse(byteArrayOf()))
        assertNull(FunctionNotificationParser.parse(byteArrayOf(0x00)))
        assertNull(FunctionNotificationParser.parse(byteArrayOf(0x0B)))
        assertNull(FunctionNotificationParser.parse(byteArrayOf(0xFF.toByte())))
    }

    @Test
    fun mirrorSelectionsRetainOriginalRenderTokenAndTouchTime() {
        val selection = HandlebarEvent.ItemSelected(
            index = 2,
            renderToken = 0x1_0000_0001L,
            pressedAt = 123_456_789L,
            timestamp = 42L
        )
        assertEquals(2, selection.index)
        assertEquals(0x1_0000_0001L, selection.renderToken)
        assertEquals(123_456_789L, selection.pressedAt)
        assertEquals(42L, selection.timestamp)
    }
}
