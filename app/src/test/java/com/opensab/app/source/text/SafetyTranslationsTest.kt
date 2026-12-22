package com.opensab.app.source.text

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * A string that lags behind falls back to English everywhere else. Not here: the rider reads these
 * right after a crash, or to find out whether anybody would be alerted.
 */
class SafetyTranslationsTest {

    private val base = strings("values")
    private val languages = resDir().listFiles().orEmpty()
        .filter { it.name.startsWith("values-") && File(it, "strings.xml").isFile }
        .associate { it.name to strings(it.name) }

    @Test
    fun everyLanguageHasEverySafetyString() {
        val safety = base.keys.filter { SAFETY.containsMatchIn(it) }
        val missing = languages.flatMap { (dir, table) -> (safety - table.keys).map { "$dir/$it" } }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun noLanguageSaysOnWhenNobodyWouldBeAlerted() {
        val wrong = (languages + ("values" to base)).flatMap { (dir, table) ->
            val on = table.getValue("settings_hub_safety_on").substringBefore(" · ")
            UNPROTECTED.filter { table[it].orEmpty().substringBefore(" · ").ifEmpty { on } == on }.map { "$dir/$it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun strings(dir: String): Map<String, String> =
        STRING.findAll(File(resDir(), "$dir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        val STRING = Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val SAFETY = Regex("^(crash_alert_|settings_safety_|settings_hub_safety_|notification_crash_|riding_cancel_|mirror_action_cancel_alert)")
        val UNPROTECTED = listOf("settings_hub_safety_no_contact", "settings_hub_safety_no_sms")
    }
}
