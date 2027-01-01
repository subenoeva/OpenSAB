package com.opensab.app.ui.settings.search

import com.opensab.app.ui.rides.RidesPresentation

internal object SettingsSearch {

    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    /** Without case, marks or signs, so a rider finds a word however it was typed. */
    fun words(text: String): List<String> =
        RidesPresentation.fold(text)
            .replace("ß", "ss").replace("œ", "oe").replace("æ", "ae")
            .split(SEPARATORS).filter(String::isNotEmpty)
}
