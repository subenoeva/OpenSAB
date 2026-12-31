package com.opensab.domain.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NavigationStripSettingsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun aNewInstallationAndOneThatNeverChoseKeepTheTurnInSight() {
        assertEquals(NavigationStripMode.ALWAYS, AppSettings().navigationStripMode)
        assertEquals(NavigationStripMode.ALWAYS, json.decodeFromString<AppSettings>("""{"autoConnect":true}""").navigationStripMode)
    }

    @Test
    fun itStaysOffAcrossARoundTrip() {
        val chosen = AppSettings(navigationStripMode = NavigationStripMode.OFF)

        val restored = json.decodeFromString<AppSettings>(json.encodeToString(AppSettings.serializer(), chosen))

        assertEquals(NavigationStripMode.OFF, restored.navigationStripMode)
    }

    @Test
    fun aModeThisVersionDoesNotKnowIsTheDefaultAndCostsNothingElse() {
        val stored = """{"navigationStripMode":"SOMETIMES","autoConnect":false}"""

        val settings = Json { ignoreUnknownKeys = true; coerceInputValues = true }.decodeFromString<AppSettings>(stored)

        assertEquals(NavigationStripMode.ALWAYS, settings.navigationStripMode)
        assertFalse(settings.autoConnect)
    }
}
