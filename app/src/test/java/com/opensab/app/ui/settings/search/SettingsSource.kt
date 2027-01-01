package com.opensab.app.ui.settings.search

import java.io.File

/** What the code of the screens says about their rows. */
internal object SettingsSource {

    private val TITLE = Regex("""\bR\.string\.(\w+_title)\b""")
    private val STRING = Regex("""\bR\.string\.(\w+)""")
    private val ROW = Regex(
        """(?<!\bfun )\b(?:SettingsSwitchItem|SettingsValueSelectorItem|SettingsSegmentedTabSelector|SettingsActionItem|""" +
            """SettingsCategory|SettingsHubRow|Group|SwitchRow)\("""
    )

    /** The sections of Settings and the two pages with a screen of their own, by file name. */
    fun files(): Map<String, String> {
        val ui = listOf("src/main/java", "app/src/main/java").map { File(it, "com/opensab/app/ui") }.first { it.isDirectory }
        val sections = File(ui, "settings").listFiles().orEmpty().filter { it.extension == "kt" }
        return (sections + File(ui, "rides/RideSettingsScreen.kt") + File(ui, "backup/BackupScreen.kt"))
            .associate { it.name to it.readText() }
    }

    /** Every `R.string.*_title`. */
    fun titles(source: String): Set<String> = TITLE.findAll(source).map { it.groupValues[1] }.toSet()

    /** The first string among the arguments of each call to a row component, in order. */
    fun rows(source: String): List<String> = ROW.findAll(source).mapNotNull { call ->
        STRING.find(arguments(source, call.range.last))?.groupValues?.get(1)
    }.toList()

    private fun arguments(source: String, open: Int): String {
        var depth = 0
        for (index in open until source.length) {
            when (source[index]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return source.substring(open, index)
            }
        }
        error("A call is never closed: ${source.substring(open).take(80)}")
    }
}
