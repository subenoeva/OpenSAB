package com.opensab.app.ui.settings.search

import com.opensab.app.R
import com.opensab.app.ui.settings.JournalSettingsUi
import com.opensab.app.ui.settings.SettingsSubScreen
import com.opensab.app.ui.settings.SettingsUiState
import com.opensab.app.ui.settings.search.SettingsSearchEntry.*
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.VoiceVerbosity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchEntryTest {

    private val entries = SettingsSearchEntry.entries

    private fun SettingsSearchEntry.strings() = listOfNotNull(title, section) + more

    @Test
    fun everyStringIsThereInEveryLanguage() {
        assertEquals(85, entries.size)
        val names = entries.flatMap { it.strings() }.map(SettingsStrings::nameOf).toSet()
        val missing = SettingsStrings.languages.flatMap { language ->
            (names - SettingsStrings.raw(language).keys).map { "$language/$it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    /** Whoever reads these strings has to fill the parameter in, or take it out. */
    @Test
    fun onlyThreeStringsTakeAParameter() {
        val expected = mapOf(
            "settings_category_paired_vehicles" to listOf("%1\$d"),
            "settings_hub_about_desc" to listOf("%1\$s"),
            "settings_cold_start_content_blocked" to listOf("%1\$s"),
        )
        for (language in SettingsStrings.languages) {
            val table = SettingsStrings.raw(language)
            val found = entries.flatMap { it.strings() }.map(SettingsStrings::nameOf).distinct()
                .associateWith { name -> PLACEHOLDER.findAll(table.getValue(name)).map { it.value }.toList() }
                .filterValues { it.isNotEmpty() }
            assertEquals(language, expected, found)
        }
    }

    /** Two rows that read the same are a duplicate for the rider, whatever their keys. */
    @Test
    fun noTwoEntriesReadTheSameInAnyLanguage() {
        for (language in SettingsStrings.languages) {
            val string = SettingsStrings.of(language)
            val repeated = entries.groupBy { SettingsSearch.words(string(it.title)) }.values.filter { it.size > 1 }
            assertEquals(language, emptyList<List<SettingsSearchEntry>>(), repeated)
        }
    }

    @Test
    fun everyPageHasOneEntryOfItsOwn() {
        assertEquals(
            SettingsPlace.entries.map { "PAGE_${it.name}" },
            entries.filter { it.name.startsWith("PAGE_") }.map { it.name },
        )
        for (place in SettingsPlace.entries) {
            val page = SettingsSearchEntry.valueOf("PAGE_${place.name}")
            assertEquals(place.title, page.title)
            assertEquals(place, page.place)
        }
        for (page in SettingsSubScreen.entries) {
            assertEquals(page.name, 1, SettingsPlace.entries.count { it.title == page.titleRes })
        }
    }

    private val all = SettingsUiState(
        settings = AppSettings(favoriteMediaPackage = "com.spotify.music", quickMessagesEnabled = true),
        installedMediaApps = listOf(MediaAppInfo("com.spotify.music", "Spotify")),
        journal = JournalSettingsUi(usedBytes = 0, limitMb = 50, overLimit = false),
    )

    private fun hidden(state: SettingsUiState) = entries.filterNot { it.isShown(state) }

    @Test
    fun everythingIsFoundWhenTheScreensShowItAll() = assertEquals(emptyList<SettingsSearchEntry>(), hidden(all))

    @Test
    fun whatAScreenHidesIsNotFound() {
        fun with(change: AppSettings.() -> AppSettings) = all.copy(settings = all.settings.change())
        assertEquals(listOf(COLD_START_CONTENT), hidden(with { copy(favoriteMediaPackage = null) }))
        assertEquals(listOf(COLD_START_CONTENT), hidden(all.copy(installedMediaApps = emptyList())))
        assertEquals(listOf(SOUND_CUES_LOUDNESS), hidden(with { copy(soundCuesEnabled = false) }))
        assertEquals(listOf(VOICE_MENUS), hidden(with { copy(voiceVerbosity = VoiceVerbosity.NONE) }))
        assertEquals(listOf(QUICK_MESSAGE_PHRASES), hidden(with { copy(quickMessagesEnabled = false) }))
        assertEquals(listOf(JOURNAL_ENABLED, JOURNAL_LIMIT, SESSIONS), hidden(all.copy(journal = null)))
    }

    /** A player that refused its library keeps its row, which says why. */
    @Test
    fun aRefusedLibraryIsStillFound() =
        assertTrue(COLD_START_CONTENT.isShown(all.copy(libraryUnavailableFor = "com.spotify.music")))

    @Test
    fun noDeveloperToolIsFound() = assertFalse(entries.any { R.string.settings_cold_start_test_title in it.strings() })

    private companion object {
        val PLACEHOLDER = Regex("""%(?:\d+\$)?[-+#0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")
    }
}
