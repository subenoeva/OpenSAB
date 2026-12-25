package com.opensab.app.ui.settings

import com.opensab.app.R
import com.opensab.app.ui.rides.map.MapBackdrop
import com.opensab.app.ui.rides.map.MapCredits
import com.opensab.app.ui.rides.map.SatelliteImagery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CreditsTest {

    /** What a map shows folded behind its (i) is always listed whole in Settings too. */
    @Test
    fun everyCreditAMapCarriesIsInTheSettingsList() {
        val listed = Credits.groups.flatMap { it.credits }.joinToString("\n") { "${it.name} ${it.notice}" }
        val expected = listOf(
            MapBackdrop.Streets to listOf("OpenFreeMap", "OpenMapTiles", "OpenStreetMap"),
            MapBackdrop.Satellite(SatelliteImagery.EOX) to listOf("OpenFreeMap", "OpenMapTiles", "OpenStreetMap", "EOX", "Copernicus"),
            MapBackdrop.Satellite(SatelliteImagery.PNOA) to listOf("OpenFreeMap", "OpenMapTiles", "OpenStreetMap", "PNOA", "Instituto Geográfico Nacional"),
        )
        for ((backdrop, holders) in expected) {
            for (holder in holders) {
                assertTrue("$holder missing for $backdrop", MapCredits.of(backdrop).contains(holder) && listed.contains(holder))
            }
        }
    }

    @Test
    fun theWeatherMapAndAiEnginesAreCredited() {
        val names = Credits.groups.flatMap { it.credits }.map { it.name }
        assertTrue(names.any { it.contains("Open-Meteo") })
        assertTrue(names.any { it.contains("MapLibre") })
        assertTrue(names.any { it.contains("LiteRT-LM") })
        assertTrue(names.any { it.contains("Qwen 2.5") })
    }

    /** The wording is the one agreed with M-Unimaster, so it is shown whole and in no other way. */
    @Test
    fun thePeopleWhoHelpedAreCreditedInTheAgreedWords() {
        val people = Credits.groups.single { it.title == R.string.settings_credits_contributors }.credits
        assertEquals(
            listOf(Credit("M-Unimaster – Beta tester and iOS version contributor", url = "https://github.com/M-Unimaster")),
            people,
        )
    }

    /** Only people go without them: whatever else is credited has terms that ask for both. */
    @Test
    fun everythingThatIsNotAPersonHasItsNoticeAndItsLicence() {
        assertEquals(
            listOf(
                R.string.settings_credits_contributors, R.string.settings_credits_maps,
                R.string.settings_credits_weather, R.string.settings_credits_libraries,
            ),
            Credits.groups.map { it.title },
        )
        val lacking = Credits.groups.filter { it.title != R.string.settings_credits_contributors }
            .flatMap { it.credits }.filter { it.notice.isBlank() || it.licence.isBlank() }
        assertEquals(emptyList<Credit>(), lacking)
        assertTrue(Credits.groups.flatMap { it.credits }.all { it.url.startsWith("https://") })
    }

    /** What GPLv3 calls the Appropriate Legal Notices: copyright, licence, right to convey and no warranty. */
    @Test
    fun theNoticeOfOpenSabIsWholeInEveryLanguage() {
        val expected = mapOf(
            "values" to listOf(
                "Copyright (C) 2026 The OpenSAB contributors",
                "GNU GPL v3 or later", "You may redistribute it and modify it", "without any warranty",
            ),
            "values-es" to listOf(
                "Copyright (C) 2026 Los colaboradores de OpenSAB",
                "GNU GPL v3 o posterior", "Puedes redistribuirlo y modificarlo", "sin ninguna garantía",
            ),
            "values-fr" to listOf(
                "Copyright (C) 2026 Les contributeurs d\\'OpenSAB",
                "GNU GPL v3 ou ultérieure", "Tu peux le redistribuer et le modifier", "sans aucune garantie",
            ),
            "values-de" to listOf(
                "Copyright (C) 2026 Die Mitwirkenden von OpenSAB",
                "GNU GPL v3 oder später", "Du darfst sie weitergeben und verändern", "ohne jede Gewährleistung",
            ),
            "values-it" to listOf(
                "Copyright (C) 2026 I collaboratori di OpenSAB",
                "GNU GPL v3 o successiva", "Puoi ridistribuirlo e modificarlo", "senza alcuna garanzia",
            ),
            "values-pt" to listOf(
                "Copyright (C) 2026 Os colaboradores do OpenSAB",
                "GNU GPL v3 ou posterior", "Podes redistribuí-lo e modificá-lo", "sem qualquer garantia",
            ),
        )
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val languages = res.listFiles().orEmpty().filter { File(it, "strings.xml").isFile }
        assertEquals(expected.keys, languages.map { it.name }.toSet())
        for (language in languages) {
            val strings = File(language, "strings.xml").readText()
            val notice = string(strings, "settings_credits_copyright") + "\n" + string(strings, "settings_credits_app")
            for (words in expected.getValue(language.name)) assertTrue("${language.name}: $words", words in notice)
            assertTrue("${language.name}: link", string(strings, "settings_credits_read_licence").isNotBlank())
        }
        assertEquals("https://www.gnu.org/licenses/gpl-3.0.html", Credits.LICENCE_URL)
    }

    private fun string(xml: String, name: String): String =
        Regex("""name="$name">([^<]*)<""").find(xml)?.let { it.groupValues[1] }.orEmpty()
}
