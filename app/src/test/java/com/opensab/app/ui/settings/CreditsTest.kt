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

    @Test
    fun theLicenceOfOpenSabSaysWhichVersionsAndThatThereIsNoWarranty() {
        val expected = mapOf(
            "values" to listOf("GNU GPL v3 or later", "without any warranty"),
            "values-es" to listOf("GNU GPL v3 o posterior", "sin ninguna garantía"),
            "values-fr" to listOf("GNU GPL v3 ou ultérieure", "sans aucune garantie"),
            "values-de" to listOf("GNU GPL v3 oder später", "ohne jede Gewährleistung"),
            "values-it" to listOf("GNU GPL v3 o successiva", "senza alcuna garanzia"),
            "values-pt" to listOf("GNU GPL v3 ou posterior", "sem qualquer garantia"),
        )
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val notices = res.listFiles().orEmpty().map { File(it, "strings.xml") }.filter { it.isFile }.associate { file ->
            file.parentFile.name to Regex("""name="settings_credits_app">([^<]*)<""").find(file.readText())?.groupValues?.get(1).orEmpty()
        }
        assertEquals(expected.keys, notices.keys)
        for ((language, words) in expected) {
            for (word in words) assertTrue("$language: $word", word in notices.getValue(language))
        }
        assertEquals("https://www.gnu.org/licenses/gpl-3.0.html", Credits.LICENCE_URL)
    }
}
