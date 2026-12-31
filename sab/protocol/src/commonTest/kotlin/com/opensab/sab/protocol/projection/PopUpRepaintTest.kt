package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertEquals

class PopUpRepaintTest {

    @Test
    fun theSpaceFitsInTheBudget() {
        val cases = listOf(
            "Hi" to "Hi ",
            "a".repeat(89) to "a".repeat(89) + " ",
            "a".repeat(90) to "a".repeat(89) + " ",
            "a".repeat(88) + "é" to "a".repeat(88) + " ",
            "a".repeat(87) + "\uD83D\uDE00" to "a".repeat(87) + " ",
            "a".repeat(120) to "a".repeat(89) + " "
        )

        for ((text, expected) in cases) {
            val padded = withTrailingSpace(text)
            assertEquals(expected, padded)
            // As it goes out, after the cut.
            val sent = ProjectionBuffer.truncateUtf8(padded, ProjectionBuffer.MAX_POPUP_TEXT_BYTES)
            assertEquals(expected, sent.decodeToString(throwOnInvalidSequence = true))
        }
    }
}
