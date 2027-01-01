package com.opensab.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageCascadeTest {

    @Test
    fun eachOneFollowsTheOneBefore() {
        val stored = listOf(null to null, "pt" to null, null to "de", "pt" to "en", "ja" to null, "pt" to "ja")
        val heard = listOf(null to null, "pt" to "pt", null to "de", "pt" to "en", null to null, "pt" to "pt")

        assertEquals(heard, stored.map { (cluster, voice) ->
            val settings = AppSettings(clusterLanguageTag = cluster, voiceLanguageTag = voice)
            resolveClusterLanguage(settings) to resolveVoiceLanguage(settings)
        })
    }

    @Test
    fun theLanguageOfTheAppLosesItsRegion() {
        assertEquals("pt", resolveAppLanguage("pt-BR"))
        for (nothing in listOf(null, "", " ", "ja")) assertNull("<$nothing>", resolveAppLanguage(nothing))
    }

    @Test
    fun aRideIsWrittenInTheLanguageOfTheVoiceWithoutAskingTheApp() {
        val notAsked = { error("not asked") }
        assertEquals("de", resolveRideTextLanguage(AppSettings(clusterLanguageTag = "pt", voiceLanguageTag = "de"), notAsked))
        assertEquals("pt", resolveRideTextLanguage(AppSettings(clusterLanguageTag = "pt"), notAsked))
        assertEquals("ja", resolveRideTextLanguage(AppSettings()) { "ja" })
        assertEquals("en", resolveRideTextLanguage(AppSettings()) { "" })
    }
}
