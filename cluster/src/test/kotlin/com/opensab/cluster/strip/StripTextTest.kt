package com.opensab.cluster.strip

import com.opensab.cluster.text.TextBudget
import org.junit.Assert.assertEquals
import org.junit.Test

class StripTextTest {

    @Test
    fun itIsOneLineOfReadableText() {
        assertEquals("a b", "\u2067 a\n\t b \u2069".forTheStrip())
        assertEquals("a b", "a\u00A0\u200Bb\u0007".forTheStrip())
        assertEquals("", "\u2067 \n\t\u00A0\u200B\uFEFF\u200D\u2069".forTheStrip())
        assertEquals("the joiners are part of how it is spelled", "👩\u200D🚀", "👩\u200D🚀".forTheStrip())

        val cut = ("a".repeat(88) + "🏍").cutTo(TextBudget.POPUP)
        assertEquals("a".repeat(88), cut)
        assertEquals("a".repeat(86) + "🏍", ("a".repeat(86) + "🏍b").cutTo(TextBudget.POPUP))
    }
}
