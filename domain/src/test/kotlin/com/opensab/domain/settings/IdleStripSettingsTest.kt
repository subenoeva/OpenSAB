package com.opensab.domain.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class IdleStripSettingsTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun AppSettings.strips() = Triple(messagePreviewMode, nowPlayingStrip, rideSummaryStrip)

    @Test
    fun everythingIsOffUntilItIsAskedFor() {
        val off = Triple(MessagePreviewMode.OFF, false, false)
        assertEquals(off, AppSettings().strips())
        assertEquals(off, json.decodeFromString<AppSettings>("""{"autoConnect":true}""").strips())
    }

    @Test
    fun theChoicesSurviveARoundTrip() {
        val chosen = AppSettings(
            messagePreviewMode = MessagePreviewMode.SENDER_AND_TEXT, nowPlayingStrip = true, rideSummaryStrip = true
        )
        val restored = json.decodeFromString<AppSettings>(json.encodeToString(AppSettings.serializer(), chosen))
        assertEquals(Triple(MessagePreviewMode.SENDER_AND_TEXT, true, true), restored.strips())
    }

    @Test
    fun aModeThisVersionDoesNotKnowIsOffAndCostsNothingElse() {
        val settings = json.decodeFromString<AppSettings>("""{"messagePreviewMode":"ALL","autoConnect":false}""")
        assertEquals(MessagePreviewMode.OFF, settings.messagePreviewMode)
        assertFalse(settings.autoConnect)
    }
}
