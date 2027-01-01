package com.opensab.app.ui.settings.search

import com.opensab.app.R
import com.opensab.app.ui.rides.RidesPresentation

/** A [SettingsSearchEntry] in the language of the rider, with its texts already in words. */
internal data class SearchableSetting(
    val entry: SettingsSearchEntry,
    val title: String,
    /** "Page › Section", or the page alone if the section has the same words. */
    val path: String,
    val titleWords: List<String>,
    val moreWords: List<String>,
    val pathWords: List<String>,
)

/** The catalogue, in its order, with the texts that [string] gives. */
internal fun searchableSettings(pairedMotorcycles: Int, string: (Int) -> String): List<SearchableSetting> =
    SettingsSearchEntry.entries.map { entry ->
        val title = string(entry.title).let {
            if (entry == SettingsSearchEntry.PAIRED_MOTORCYCLES) it.format(pairedMotorcycles) else it
        }
        val path = entry.path(string)
        SearchableSetting(
            entry = entry,
            title = title,
            path = path,
            titleWords = SettingsSearch.words(title),
            // These are never shown, and nobody looks for the version or the player that goes there.
            moreWords = entry.more.flatMap { SettingsSearch.words(string(it).replace("%1\$s", "")) },
            pathWords = SettingsSearch.words(path),
        )
    }

private fun SettingsSearchEntry.path(string: (Int) -> String): String {
    val section = section?.let(string)
    // The entry of a page is not inside it, but in a group of the index.
    if (title == place.title) return section ?: string(R.string.settings_title)
    val page = string(place.title)
    return if (section == null || SettingsSearch.words(section) == SettingsSearch.words(page)) page else "$page › $section"
}

internal object SettingsSearch {

    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    /** Without case, marks or signs, so a rider finds a word however it was typed. */
    fun words(text: String): List<String> =
        RidesPresentation.fold(text)
            .replace("ß", "ss").replace("œ", "oe").replace("æ", "ae")
            .split(SEPARATORS).filter(String::isNotEmpty)

    /**
     * Every word has to be somewhere in the setting, in any order. The best matches go first, and what
     * ties keeps the order of [settings]. Null when there is nothing to search for; empty when nothing
     * matches.
     */
    fun find(query: String, settings: List<SearchableSetting>): List<SearchableSetting>? {
        val wanted = words(query).ifEmpty { return null }
        return settings
            .mapNotNull { setting -> setting.level(wanted)?.let { setting to it } }
            .sortedBy { (_, level) -> level }
            .map { (setting, _) -> setting }
    }

    /** That of the worst of its words, or null if one is nowhere. */
    private fun SearchableSetting.level(wanted: List<String>): Int? =
        wanted.maxOf { level(it) ?: return null }

    private fun SearchableSetting.level(word: String): Int? = when {
        titleWords.any { it.startsWith(word) } -> 0
        titleWords.any { it.matches(word) } -> 1
        moreWords.any { it.matches(word) } -> 2
        pathWords.any { it.matches(word) } -> 3
        else -> null
    }

    /** In the middle too, as German compounds need, but not for the few letters that are in any word. */
    private fun String.matches(word: String): Boolean =
        startsWith(word) || word.length >= MIDDLE_LENGTH && word in this

    private const val MIDDLE_LENGTH = 4
}
