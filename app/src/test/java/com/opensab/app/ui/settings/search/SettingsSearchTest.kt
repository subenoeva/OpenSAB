package com.opensab.app.ui.settings.search

import com.opensab.app.ui.settings.search.SettingsSearchEntry.*
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {

    private fun index(language: String) = searchableSettings(pairedMotorcycles = 2, SettingsStrings.of(language))

    private fun found(language: String, query: String) = SettingsSearch.find(query, index(language))!!.map { it.entry }

    /** A setting with these words, to test the order without depending on any translation. */
    private fun setting(entry: SettingsSearchEntry, title: String, more: String = "", path: String = "") =
        SearchableSetting(entry, title, path, SettingsSearch.words(title), SettingsSearch.words(more), SettingsSearch.words(path))

    private fun order(query: String, vararg settings: SearchableSetting) =
        SettingsSearch.find(query, settings.toList())!!.map { it.entry }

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

    @Test
    fun aTitleComesBeforeADescriptionAndThatBeforeAPage() {
        val found = order(
            "gps",
            setting(NAV_STRIP, "Next turn", path = "GPS"),
            setting(AI_RIDES, "Rides", more = "From the GPS"),
            setting(THEME, "radiogpsx"),
            setting(RIDE_GPS_RATE, "GPS rate"),
        )
        assertEquals(listOf(RIDE_GPS_RATE, AI_RIDES, NAV_STRIP), found)
    }

    @Test
    fun theMiddleOfAWordCountsFromFourLetters() {
        val middle = setting(AUTO_RESUME, "autostart")
        assertEquals(listOf(WELCOME, AUTO_RESUME), order("start", middle, setting(WELCOME, "Start page")))
        assertEquals(emptyList<SettingsSearchEntry>(), order("art", middle))
    }

    @Test
    fun everyWordHasToBeSomewhereInAnyOrder() {
        val split = setting(QUICK_MESSAGES, "Quick messages", more = "to favorites")
        assertEquals(listOf(QUICK_MESSAGES), order("favorites quick", split))
        assertEquals(listOf(QUICK_MESSAGES), order("quick", split))
        assertEquals(emptyList<SettingsSearchEntry>(), order("quick zzz", split))
        assertEquals(
            "as good as its worst word",
            listOf(QUICK_REPLIES, QUICK_MESSAGES),
            order("favorites quick", split, setting(QUICK_REPLIES, "Quick favorites")),
        )
    }

    @Test
    fun whatTiesKeepsTheOrderOfTheScreens() {
        val tied = listOf(THEME, AUTO_CONNECT, RESET_ALL).map { setting(it, "Menu $it") }.toTypedArray()
        assertEquals(listOf(THEME, AUTO_CONNECT, RESET_ALL), order("menu", *tied))
    }

    @Test
    fun theResultsOfTheRealTexts() {
        val expected = listOf(
            Triple("es", "volumen", listOf(HANDLEBAR_VOLUME, SOUND_CUES_LOUDNESS)),
            Triple("es", "gps", listOf(INTERCEPT_GPS, RIDE_GPS_RATE, AI_RIDES, NAV_STRIP)),
            Triple("es", "sos", listOf(CRASH_DETECTION)),
            Triple("es", "añade", listOf(QUICK_MESSAGES, GARAGE_IN_MENU, GARAGE_ACTIONS, BACKUP_GPX)),
            Triple("es", "anade", listOf(QUICK_MESSAGES, GARAGE_IN_MENU, GARAGE_ACTIONS, BACKUP_GPX)),
            Triple("es", "microfono", listOf(PAGE_PERMISSIONS)),
            Triple("es", "licencias", listOf(PAGE_ABOUT)),
            Triple("es", "silenciando", listOf(HOLD_DOWN)),
            Triple("es", "biblioteca", listOf(COLD_START_CONTENT)),
            Triple("de", "straße", listOf(RIDE_STREET_MAP)),
            Triple("de", "STRASSE", listOf(RIDE_STREET_MAP)),
            Triple("fr", "reponses rapides", listOf(QUICK_REPLIES, AI_REPLIES, BACKUP_EXPORT)),
            Triple("it", "unita", listOf(TEMPERATURE_UNIT, RIDE_UNITS)),
            Triple("en", "dark", listOf(THEME)),
        )
        for ((language, query, entries) in expected) assertEquals("$language $query", entries, found(language, query))
    }

    @Test
    fun theFirstResultsOfTheRealTexts() {
        for (query in listOf("musica", "MÚSICA")) {
            assertEquals(query, 13, found("es", query).size)
            assertEquals(query, listOf(PAGE_AUDIO, FAVORITE_PLAYER), found("es", query).take(2))
        }
        assertEquals(15, found("pt", "ligacao").size)
        assertEquals(listOf(PAGE_BIKE, AUTO_CONNECT, AUTO_DISCONNECT), found("pt", "ligacao").take(3))
        assertEquals(found("en", "Auto-Connect"), found("en", "auto connect"))
        assertEquals(AUTO_CONNECT, found("en", "auto connect").first())
    }

    @Test
    fun aQueryWithNoWordsIsNoSearch() {
        for (nothing in listOf("", "  ", "¿?", "▼")) assertNull(nothing, SettingsSearch.find(nothing, index("en")))
        assertEquals(emptyList<SettingsSearchEntry>(), found("en", "zzz"))
    }

    @Test
    fun everyWordOfEveryTitleFindsItOnce() {
        for (language in SettingsStrings.languages) {
            val index = index(language)
            for (setting in index) for (word in setting.titleWords) {
                val found = SettingsSearch.find(word, index)!!.map { it.entry }
                assertTrue("$language: $word does not find ${setting.entry}", setting.entry in found)
                assertEquals("$language: $word", found.distinct(), found)
            }
        }
    }

    @Test
    fun noParameterIsLeftInTheTexts() {
        for (language in SettingsStrings.languages) {
            val index = index(language)
            for (setting in index) assertFalse("$language: $setting", '%' in setting.title || '%' in setting.path)
            assertTrue(language, "2" in index.single { it.entry == PAIRED_MOTORCYCLES }.title)
            for (entry in listOf(PAGE_ABOUT, COLD_START_CONTENT)) {
                val words = index.single { it.entry == entry }.moreWords
                assertEquals("$language: $entry", emptySet<String>(), words intersect setOf("1", "s", "1s"))
            }
        }
    }

    @Test
    fun thePathSaysThePageAndTheCard() {
        val paths = index("en").associate { it.entry to it.path }
        assertEquals("Audio, music & voice › Sound Cues", paths[SOUND_CUES])
        assertEquals("the card is called like the page", "Garage & webhooks", paths[GARAGE_PROMPTS])
        assertEquals("Navigation & weather", paths[GPX_ROUTE])
        assertEquals("System", paths[PAGE_BACKUP])
        assertEquals("Settings", paths[PAGE_PERMISSIONS])
    }
}
