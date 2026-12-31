package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WelcomeScreenTest {

    @Test
    fun itIsAMenuWithTwoWhiteLinesOnGreen() {
        val frame = welcomeScreen(requestId = 7, connecting = "Conectando")

        assertEquals(7, frame.requestId)
        assertNull(frame.headerText)
        assertNull(frame.headerTextColorId)
        assertEquals(
            List(5) { IconId.IC_NONE },
            listOf(
                frame.upActionIconId, frame.downActionIconId, frame.leftActionIconId, frame.rightActionIconId,
                frame.contentIconId
            )
        )
        assertEquals(ColorId.GREEN_LIGHT, frame.headerBgColorId)
        assertEquals(ColorId.GREEN_LIGHT, frame.bodyBgColorId)
        assertEquals("OpenSAB" to ColorId.PURE_WHITE, frame.contentTextLine1 to frame.contentTextColorIdLine1)
        assertEquals("Conectando" to ColorId.PURE_WHITE, frame.contentTextLine2 to frame.contentTextColorIdLine2)
        assertTrue(frame.encode().isNotEmpty())
    }
}
