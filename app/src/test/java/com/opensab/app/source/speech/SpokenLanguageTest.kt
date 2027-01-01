package com.opensab.app.source.speech

import com.opensab.app.source.text.AppLanguageState
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class SpokenLanguageTest {

    private val mexican = Locale.forLanguageTag("es-MX")
    private val app = AppLanguageState(isSelectable = true, chosen = null, locales = listOf(mexican, Locale.US), spoken = mexican)

    private fun assertSpeaks(tag: String, settings: AppSettings) {
        val locale = Locale.forLanguageTag(tag)
        assertEquals(locale, voiceLocale(settings, app))
        assertEquals(listOf(locale), wordLocales(settings, app))
    }

    /** A region lost on the way could be another voice for somebody who never chose anything. */
    @Test
    fun untouchedItIsTheVoiceOfThePhoneRegionIncluded() {
        assertEquals(mexican, voiceLocale(AppSettings(), app))
        assertEquals(listOf(mexican, Locale.US), wordLocales(AppSettings(), app))
    }

    @Test
    fun aLanguageOfItsOwnHasItsOwnWords() {
        assertSpeaks("de", AppSettings(voiceLanguageTag = "de"))
        assertSpeaks("pt", AppSettings(clusterLanguageTag = "pt"))
        assertSpeaks("pt", AppSettings(clusterLanguageTag = "pt", voiceLanguageTag = "ja"))
    }
}
