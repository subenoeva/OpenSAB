package com.opensab.app.source.text

import com.opensab.app.R
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.TextBudget
import com.opensab.domain.weather.WmoCaption
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.domain.settings.ClusterLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language the app ships, checked against `values/`.
 *
 * All of them are complete: a string added to `values/` is added to every language with it. A
 * translation also has to be one the code can use, so a key that no longer exists, a different set of
 * placeholders or a cluster line longer than its slot is a failure too.
 */
class TranslationsTest {

    private val base = table("values")
    private val translations = translatedDirs().associateWith(::table)

    @Test
    fun everyShippedLanguageIsOfferedInTheSystemLanguagePicker() {
        val offered = elements(File(resDir(), "xml/locales_config.xml"))
            .filter { it.tagName == "locale" }
            .map { it.getAttribute("android:name") }

        assertEquals(listOf("de", "en", "es", "fr", "it", "pt"), offered.sorted())
        assertEquals(offered.sorted(), (translations.keys.map { it.removePrefix("values-") } + "en").sorted())
        assertEquals("the languages of the cluster", offered, ClusterLanguage.TAGS)
        val manifest = File(resDir().parentFile, "AndroidManifest.xml").readText()
        assertTrue("android:localeConfig=\"@xml/locales_config\"" in manifest)
    }

    @Test
    fun everyLanguageHasEveryString() {
        val missing = translations.flatMap { (dir, table) -> (base.keys - table.keys - BRAND).map { "$dir/$it" } }
        assertEquals(emptyList<String>(), missing.sorted())
    }

    /** These texts say what goes into a file that is not encrypted: no rider should have to guess them. */
    @Test
    fun everyLanguageHasEveryBackupText() {
        val names = base.keys.filter { it.startsWith("backup_") }
        assertTrue(names.size >= 40)
        assertEquals(emptyList<String>(), translations.flatMap { (dir, table) -> (names - table.keys).map { "$dir/$it" } }.sorted())
    }

    @Test
    fun noTranslationOutlivesItsEnglishString() {
        assertEquals(emptyList<String>(), problems { name, _ -> if (name in base) null else "not in values/" })
    }

    @Test
    fun noTranslationIsBlank() {
        assertEquals(
            emptyList<String>(),
            problems { _, entry -> "blank".takeIf { entry.texts.values.any(String::isBlank) } }
        )
    }

    /** A placeholder lost or retyped in translation crashes `getString` on that language only. */
    @Test
    fun everyTranslationKeepsThePlaceholders() {
        val breaches = problems { name, entry ->
            val english = base[name] ?: return@problems null
            if (entry.kind != english.kind) return@problems "${entry.kind} instead of ${english.kind}"
            entry.texts.entries.firstNotNullOfOrNull { (part, text) ->
                val expected = placeholders(english.texts["other"] ?: english.texts[part].orEmpty())
                val actual = placeholders(text)
                // A singular may leave its number out ("this zone"), as English does.
                val numberLeftOut = part == "one" && actual.isEmpty()
                "$part has $actual, not $expected".takeIf { actual != expected && !numberLeftOut }
            }
        }
        assertEquals(emptyList<String>(), breaches)
    }

    @Test
    fun everyPluralDeclaresOtherAndEveryArrayKeepsItsLength() {
        val breaches = problems { name, entry ->
            when (entry.kind) {
                "plurals" -> "no other quantity".takeIf { "other" !in entry.texts }
                "string-array" -> "has ${entry.texts.size} items".takeIf { entry.texts.size != base[name]?.texts?.size }
                else -> null
            }
        }
        assertEquals(emptyList<String>(), breaches)
    }

    /** A bare apostrophe breaks the resource merge, and a bare straight quote silently disappears. */
    @Test
    fun everyApostropheAndQuoteIsEscaped() {
        val bare = Regex("""(?<!\\)['"]""")
        assertEquals(
            emptyList<String>(),
            problems { _, entry -> "bare quote".takeIf { entry.texts.values.any(bare::containsMatchIn) } }
        )
    }

    /** The budgets of [StringResourcesTest], for every language. Quick replies are painted too. */
    @Test
    fun everyClusterStringFitsItsSlot() {
        val names = R.string::class.java.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name }
        val budgets = ClusterToken.entries.associate { names.getValue(it.string()) to it.budget.maxBytes } +
            WmoCaption.entries.associate { names.getValue(it.string()) to TextBudget.LINE.maxBytes - WEATHER_PREFIX_BYTES } +
            (QUICK_REPLIES to TextBudget.LINE.maxBytes) +
            (QUICK_MESSAGES to TextBudget.LINE.maxBytes)

        val breaches = problems { name, entry ->
            val budget = budgets[name] ?: return@problems null
            entry.texts.values.map { unescape(it).toByteArray(Charsets.UTF_8).size }
                .firstOrNull { it > budget }
                ?.let { "$it B > $budget" }
        }
        assertEquals(emptyList<String>(), breaches)
    }

    /** `ß` and `œ` have no decomposition, so a segment cluster would paint a question mark. */
    @Test
    fun everyClusterStringSurvivesTheSegmentFold() {
        val sanitizer = AsciiFoldingTextSanitizer()
        val breaches = problems { name, entry ->
            if (!name.startsWith("cluster_") && name !in setOf(QUICK_REPLIES, QUICK_MESSAGES)) return@problems null
            entry.texts.values.firstOrNull { text -> sanitizer.toAscii(unescape(text)).count { it == '?' } != text.count { it == '?' } }
        }
        assertEquals(emptyList<String>(), breaches)
    }

    /**
     * Read at a glance after a fall, in all six languages. The dash photographed cuts a line, with an
     * ellipsis, after the width of some eleven digits.
     */
    @Test
    fun theCrashAlertFitsAndIsTranslatedInEveryLanguage() {
        val names = base.keys.filter { it.startsWith("cluster_crash_") }
        assertEquals(8, names.size)

        val problems = inEveryLanguage { dir, line ->
            names.mapNotNull { name ->
                val text = line(name)
                when {
                    text.length > 11 -> "$dir/$name has ${text.length} characters"
                    text != text.trim() || '\u00A0' in text -> "$dir/$name has a space the panel may not have"
                    dir != "values" && name in setOf("cluster_crash_title", "cluster_crash_cancel") &&
                        text == unescape(base.getValue(name).texts.values.single()) -> "$dir/$name is in English"
                    else -> null
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
        assertEquals(5, translations.size)
    }

    /** Whether the SOS left is told by the first letters, so a panel that cuts sooner than that one still tells it. */
    @Test
    fun howTheSosEndedIsNeverMistakenEvenCutShort() {
        val problems = inEveryLanguage { dir, line ->
            val outcomes = listOf("sending", "sent", "failed", "unconfirmed").map { line("cluster_crash_$it") }
            listOfNotNull(
                "$dir: $outcomes".takeIf { outcomes.map { it.take(6) }.toSet().size < outcomes.size },
                "$dir: a test reads as a real one".takeIf { line("cluster_crash_test") == "OK" },
            )
        }
        assertEquals(emptyList<String>(), problems)
    }

    /** The lines of the garage prompt. "Door" goes last in most languages and is what must not be cut. */
    @Test
    fun theGaragePromptFitsInEveryLanguage() {
        val limits = mapOf(
            "cluster_garage_open" to 11,
            "cluster_garage_done" to 11,
            "cluster_garage_failed" to 11,
            "cluster_garage_uncertain" to 13,
        )
        val problems = inEveryLanguage { dir, line ->
            limits.mapNotNull { (name, limit) -> "$dir/$name: ${line(name)}".takeIf { line(name).length > limit } }
        }
        assertEquals(emptyList<String>(), problems)
    }

    private fun inEveryLanguage(check: (dir: String, line: (String) -> String) -> List<String>): List<String> =
        (translations + ("values" to base)).flatMap { (dir, table) ->
            check(dir) { name -> unescape(table.getValue(name).texts.values.single()) }
        }.sorted()

    private class Entry(val kind: String, val texts: Map<String, String>)

    private fun problems(check: (name: String, entry: Entry) -> String?): List<String> =
        translations.flatMap { (dir, table) ->
            table.mapNotNull { (name, entry) -> check(name, entry)?.let { "$dir/$name: $it" } }
        }.sorted()

    private fun placeholders(text: String): List<String> =
        PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    private fun unescape(text: String): String = text.replace("\\'", "'").replace("\\\"", "\"")

    private fun translatedDirs(): List<String> =
        resDir().listFiles().orEmpty()
            .filter { it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            .map { it.name }

    private fun table(dir: String): Map<String, Entry> =
        elements(File(resDir(), "$dir/strings.xml")).associate { element ->
            val texts = when (element.tagName) {
                "plurals" -> element.children().associate { it.getAttribute("quantity") to it.textContent }
                "string-array" -> element.children().withIndex().associate { (index, item) -> "$index" to item.textContent }
                else -> mapOf("text" to element.textContent)
            }
            element.getAttribute("name") to Entry(element.tagName, texts)
        }

    private fun elements(file: File): List<Element> =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.children()

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map(childNodes::item).filterIsInstance<Element>()

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        const val WEATHER_PREFIX_BYTES = 7

        /** The same in every language, and the debug build only renames it in `values/` and `values-es/`. */
        const val BRAND = "app_name"
        const val QUICK_REPLIES = "default_quick_replies"
        const val QUICK_MESSAGES = "default_quick_messages"
        val PLACEHOLDER = Regex("""%(?:\d+\$)?[-+#0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")
    }
}
