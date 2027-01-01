package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PopUpFunctionTest {

    @Test
    fun theIdleStripsGoBelowTheTurn() {
        val byRank = PopUpFunction.entries.sortedBy { it.rank }

        assertEquals(
            listOf(
                PopUpFunction.CALL, PopUpFunction.VOICE_INPUT, PopUpFunction.NAVIGATION,
                PopUpFunction.MESSAGE_PREVIEW, PopUpFunction.NOW_PLAYING, PopUpFunction.RIDE_SUMMARY
            ),
            byRank
        )
        assertEquals(listOf(true, true, false, false, false, false), byRank.map { it.coversPage })
        assertEquals(
            listOf(ActiveIndicator.PHONE, ActiveIndicator.MESSAGE, ActiveIndicator.NAVIGATION, null, null, null),
            byRank.map { it.indicator }
        )
        assertEquals(listOf(true, true, true, false, false, true), byRank.map { it.repaintsAfterPress })
        assertEquals(byRank.takeLast(3).toSet(), PopUpFunction.IDLE_STRIPS)
    }

    @Test
    fun aPopUpDoesNotPrintWhatItSays() {
        val printed = PopUpContent("Ana: see you", ColorId.BLUE, IconId.MESSAGE).toString()

        assertFalse("Ana" in printed, printed)
        assertTrue("textChars=12" in printed, printed)
    }

    @Test
    fun aPopUpSaysSomethingAndItsRightButtonNeedsALeftOne() {
        val answer = PopUpButton(IconId.POPUP_CALL, ColorId.POSITIVE)

        assertFailsWith<IllegalArgumentException> { PopUpContent("", ColorId.GREY_LIGHT) }
        assertFailsWith<IllegalArgumentException> { PopUpContent("Ana", ColorId.GREY_LIGHT, right = answer) }
        assertEquals(answer, PopUpContent("Ana", ColorId.GREY_LIGHT, left = answer).left)
    }
}
