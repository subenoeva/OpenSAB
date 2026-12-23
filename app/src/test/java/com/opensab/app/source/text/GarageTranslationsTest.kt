package com.opensab.app.source.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The words that say which door opens and whether it did are in every language the app ships. */
class GarageTranslationsTest {

    @Test
    fun everyLanguageHasTheGarageOnDemandTexts() {
        val garage = names("values").filter(GARAGE::containsMatchIn)
        assertTrue("found only ${garage.size}", garage.size >= 30)

        val missing = resDir().listFiles().orEmpty()
            .filter { File(it, "strings.xml").isFile && it.name != "values" }
            .flatMap { dir -> (garage - names(dir.name)).map { "${dir.name}/$it" } }

        assertEquals(emptyList<String>(), missing)
    }

    private fun names(dir: String): Set<String> =
        Regex("""<string name="(\w+)"""").findAll(File(resDir(), "$dir/strings.xml").readText())
            .map { it.groupValues[1] }.toSet()

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        val GARAGE = Regex(
            "^(settings_garage_root_menu_|settings_hold_down_|cluster_header_garage|cluster_garage_|" +
                "garage_|speech_root_garage|speech_garage_|mirror_action_open_garage|mirror_action_switch_music)"
        )
    }
}
