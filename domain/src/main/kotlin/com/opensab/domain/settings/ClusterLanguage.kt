package com.opensab.domain.settings

import java.util.Locale

/**
 * The languages the cluster can be set to on its own. They are the ones the app is translated to, by
 * the tag of [AppSettings.clusterLanguageTag].
 */
object ClusterLanguage {

    val TAGS: List<String> = listOf("en", "es", "de", "fr", "it", "pt")

    /** Null is the language of the app, and so is a tag there are no words for. */
    fun localeOf(tag: String?): Locale? = tag?.takeIf { it in TAGS }?.let(Locale::forLanguageTag)

    /** The name of the language in that language, which its speakers find whatever the app is in. */
    fun nameOf(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    }
}
