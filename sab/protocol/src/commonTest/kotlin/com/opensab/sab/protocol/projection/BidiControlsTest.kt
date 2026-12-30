package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertEquals

class BidiControlsTest {

    @Test
    fun removesEveryDirectionMark() {
        val marks = listOf('\u061C', '\u200E', '\u200F') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

        for (mark in marks) {
            assertEquals("ab", "${mark}a${mark}b$mark".withoutBidiControls(), "U+${mark.code.toString(16)}")
        }
    }

    @Test
    fun leavesNothingOfATextMadeOnlyOfMarks() {
        assertEquals("", "\u2068\u2069".withoutBidiControls())
    }

    /** They look just as invisible, but Persian, the Indic scripts and composed emoji are spelled with them. */
    @Test
    fun keepsTheJoiners() {
        val persian = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645"
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"

        assertEquals(persian, persian.withoutBidiControls())
        assertEquals(family, family.withoutBidiControls())
    }

    @Test
    fun keepsTheNeighboursOfTheRemovedRanges() {
        val neighbours = "\u061B\u061D\u200B\u2010\u2029\u202F\u2065\u206A"

        assertEquals(neighbours, neighbours.withoutBidiControls())
    }

    @Test
    fun keepsArabicLettersAndDropsTheMarksAroundThem() {
        val arabic = "\u0634\u0627\u0631\u0639"

        assertEquals(arabic, "\u2067$arabic\u2069".withoutBidiControls())
    }

    @Test
    fun returnsAPlainTextAsItCame() {
        assertEquals("Calle Alcal\u00E1, 42", "Calle Alcal\u00E1, 42".withoutBidiControls())
    }
}
