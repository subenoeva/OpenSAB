package com.opensab.sab.session.projection

import org.junit.Assert.assertEquals
import org.junit.Test

class MeasuredGlyphsTest {

    private fun assertUntouched(text: String) = assertEquals(text, MeasuredGlyphs.adapt(text))

    @Test
    fun `keeps every accent and symbol the cluster was seen to paint`() {
        assertUntouched("ÁÉÍÓÚ ÑÇ àèìòù âêîôû ü")
        assertUntouched("ß øå æœ ¿¡")
        assertUntouched("25°C 80% ±×÷ ≤≥ ≠ ∞")
        assertUntouched("← ↑ → ↓ ↖ ↗")
        assertUntouched("αβγδ ΩΣ АБВГД ЖЯ")
    }

    @Test
    fun `composes decomposed accents, which the cluster paints as an asterisk`() {
        assertEquals("Caf\u00E9", MeasuredGlyphs.adapt("Cafe\u0301"))
    }

    @Test
    fun `drops a combining accent that has no composed letter`() {
        assertEquals("q", MeasuredGlyphs.adapt("q\u0301"))
    }

    @Test
    fun `turns hollow arrows into the plain ones`() {
        assertEquals("← ↑ → ↓", MeasuredGlyphs.adapt("⇦ ⇧ ⇨ ⇩"))
    }

    @Test
    fun `draws block bars in ascii`() {
        assertEquals("####----", MeasuredGlyphs.adapt("███▌░░░░"))
        assertEquals("########", MeasuredGlyphs.adapt("▁▂▃▄▅▆▇█"))
    }

    @Test
    fun `draws boxes and figures in ascii`() {
        assertEquals("|-++++", MeasuredGlyphs.adapt("│─┌┐└┼"))
        assertEquals("<>^v", MeasuredGlyphs.adapt("◀▶▲▼"))
        assertEquals("- - - -", MeasuredGlyphs.adapt("● ○ ◆ ◇"))
    }

    @Test
    fun `a line break or a tab becomes one space`() {
        assertEquals("A B C D", MeasuredGlyphs.adapt("A\nB\r\nC\tD"))
    }

    @Test
    fun `leaves scripts nobody measured as they are sent today`() {
        assertUntouched("東京 กรุงเทพ 서울 🏍")
        assertUntouched("“AC/DC” – 10 €…")
    }

    @Test
    fun `text made only of stray accents ends up empty`() {
        assertEquals("", MeasuredGlyphs.adapt("\u0301"))
    }
}
