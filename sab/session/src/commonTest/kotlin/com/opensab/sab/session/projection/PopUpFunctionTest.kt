package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PopUpFunctionTest {

    @Test
    fun aCallOutranksVoiceAndVoiceOutranksNavigation() {
        val byRank = PopUpFunction.entries.sortedBy { it.rank }

        assertEquals(listOf(PopUpFunction.CALL, PopUpFunction.VOICE_INPUT, PopUpFunction.NAVIGATION), byRank)
        assertEquals(listOf(true, true, false), byRank.map { it.coversPage })
    }

    @Test
    fun aPopUpSaysSomethingAndItsRightButtonNeedsALeftOne() {
        val answer = PopUpButton(IconId.POPUP_CALL, ColorId.POSITIVE)

        assertFailsWith<IllegalArgumentException> { PopUpContent("", ColorId.GREY_LIGHT) }
        assertFailsWith<IllegalArgumentException> { PopUpContent("Ana", ColorId.GREY_LIGHT, right = answer) }
        assertEquals(answer, PopUpContent("Ana", ColorId.GREY_LIGHT, left = answer).left)
    }
}
