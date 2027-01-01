package com.opensab.app.ui.settings.search

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSearchTest {

    @Test
    fun wordsLoseTheirCaseAndTheirMarks() {
        assertEquals(listOf("telefono"), SettingsSearch.words("TELÉFONO"))
        assertEquals(listOf("anade", "francais", "menu"), SettingsSearch.words("Añade français Menü"))
        assertEquals("already decomposed", listOf("musica"), SettingsSearch.words("mu\u0301sica"))
    }

    /** They have no decomposition, and a rider types them both ways. */
    @Test
    fun lettersJoinedInOneAreSpelledOut() {
        assertEquals(listOf("strasse"), SettingsSearch.words("Straße"))
        assertEquals(SettingsSearch.words("STRASSE"), SettingsSearch.words("straße"))
        assertEquals(listOf("coeur", "aequo"), SettingsSearch.words("cœur æquo"))
    }

    @Test
    fun whatIsNeitherLetterNorNumberSeparates() {
        assertEquals(SettingsSearch.words("auto connect"), SettingsSearch.words("  Auto-Connect "))
        assertEquals(listOf("l", "ecran", "0x1805"), SettingsSearch.words("l'écran\n(0x1805)"))
        for (nothing in listOf("", "   ", "¿?", "▼", "\u0301")) {
            assertEquals(nothing, emptyList<String>(), SettingsSearch.words(nothing))
        }
    }

    @Test
    fun theLanguageOfThePhoneDoesNotChangeTheFold() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            assertEquals(listOf("idioma", "istanbul"), SettingsSearch.words("IDIOMA İstanbul"))
        } finally {
            Locale.setDefault(before)
        }
    }
}
