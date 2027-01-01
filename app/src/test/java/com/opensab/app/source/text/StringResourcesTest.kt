package com.opensab.app.source.text

import com.opensab.app.R
import com.opensab.app.source.speech.HandlebarNames
import com.opensab.app.source.speech.phrases
import com.opensab.app.source.speech.string
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.TextBudget
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.weather.WmoCaption
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the compiler cannot see about the string tables: the exhaustive `when`s only check
 * `values/`, so a string forgotten in `values-es/` compiles and shows the rider an English word on
 * a Spanish phone.
 */
class StringResourcesTest {

    private val base = File(resDir(), "values/strings.xml")
    private val spanish = File(resDir(), "values-es/strings.xml")

    @Test
    fun everyMirrorLabelAndSpokenPhraseIsTranslated() {
        val guarded = names(base).filter { it.startsWith("mirror_action_") || it.startsWith("speech_") }
        assertTrue("found only ${guarded.size} guarded strings", guarded.size >= 20)
        assertEquals(emptyList<String>(), guarded.filter { it !in names(spanish) }.sorted())
    }

    @Test
    fun everySpeechStringIsTranslated() = assertParity("speech_", floor = 15)

    @Test
    fun everyPermissionLabelIsTranslated() = assertParity("permission_", floor = 20)

    @Test
    fun everySettingsLabelIsTranslated() = assertParity("settings_", floor = 70)

    @Test
    fun everySessionsLabelIsTranslated() = assertParity("sessions_", floor = 18)

    @Test
    fun everyRideLogLabelIsTranslated() = assertParity("rides_", floor = 20)

    @Test
    fun everyRidingMenuLabelIsTranslated() = assertParity("riding_", floor = 15)

    /** Nothing else on the screen tells why the dash shows no page, so an English line here explains nothing. */
    @Test
    fun everyLanguageWordsTheIndicatorsOnlyDash() = assertTranslated("riding_dash_indicators_only")

    @Test
    fun everyBackupLabelIsTranslated() = assertParity("backup_", floor = 40)

    @Test
    fun everyUpdateLabelIsTranslated() = assertParity("update_", floor = 35)

    @Test
    fun everyGpxRouteLabelIsTranslated() = assertParity("gpx_route_", floor = 30)

    /** The bearing shares the cluster's second line with what is wrong, and neither may be cut. */
    @Test
    fun everyGpxRouteBearingFitsBesideItsStatus() {
        val bearings = listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")
        for ((dir, strings) in valuesByDir()) {
            for (status in listOf("off", "wrong_way", "start", "end")) for (bearing in bearings) {
                val line = "${strings.getValue("gpx_route_$status")} - ${strings.getValue("gpx_route_$bearing")}"
                assertTrue("$dir: $line", line.toByteArray().size <= 30)
            }
        }
    }

    @Test
    fun everyClusterTokenIsTranslated() = assertParity("cluster_", floor = 50)

    @Test
    fun everyPhraseWithHelpDeclaresBothPartsInXml() {
        val missing = mutableListOf<String>()
        for ((dir, strings) in valuesByDir()) {
            for (token in SpeechToken.entries) {
                val phrases = token.phrases()
                val help = phrases.help ?: continue
                for (id in listOf(phrases.tft, help)) {
                    val name = resourceNames().getValue(id)
                    if (strings[name].isNullOrBlank()) missing += "$dir/$name ($token)"
                }
            }
        }
        assertEquals(emptyList<String>(), missing.sorted())
    }

    /**
     * The button names are woven into the help, so a language with one and not the other would mix
     * two in the same sentence. The one place where a translation may not lag behind English.
     */
    @Test
    fun noLanguageMixesItsHelpWithEnglish() {
        val needed = names(base).filter {
            it.startsWith("speech_") && (it.endsWith("_help") || it.startsWith("speech_help_") || it.startsWith("speech_button_"))
        }
        assertTrue("found only ${needed.size} help strings", needed.size >= 50)
        val missing = everyLanguage().flatMap { (dir, strings) -> needed.filter { it !in strings }.map { "$dir/$it" } }
        assertEquals(emptyList<String>(), missing.sorted())
    }

    /** Read at a glance on the road, while the link comes back. */
    @Test
    fun everyLanguageWordsTheRecovery() {
        assertTranslated("dashboard_step_recovering_link", "dashboard_stop_reconnecting", "notification_reconnecting_text")
    }

    @Test
    fun everyLanguageWordsTheResumeNotice() {
        assertTranslated("resume_notice_title", "resume_notice_text")
    }

    @Test
    fun everyLanguageNamesThePairedMotorcycles() {
        assertTranslated("scan_bonded_motorcycles")
    }

    @Test
    fun everyLanguageWordsPairingAgain() {
        assertTranslated("scan_error_not_bonded", "connection_problem_pair_again")
    }

    @Test
    fun everyLanguageWordsTheNavigationStrip() {
        assertTranslated(
            "settings_nav_strip_title",
            "settings_nav_strip_always", "settings_nav_strip_when_needed", "settings_nav_strip_off",
            "settings_nav_strip_always_desc", "settings_nav_strip_when_needed_desc", "settings_nav_strip_off_desc"
        )
    }

    @Test
    fun everyLanguageWordsTheBottomStrip() {
        assertTranslated(
            "settings_strip_category", "settings_strip_note",
            "settings_strip_message_title",
            "settings_strip_message_off", "settings_strip_message_sender", "settings_strip_message_text",
            "settings_strip_message_off_desc", "settings_strip_message_sender_desc", "settings_strip_message_text_desc",
            "settings_strip_message_unused",
            "settings_strip_music_title", "settings_strip_music_desc",
            "settings_strip_ride_title", "settings_strip_ride_desc"
        )
    }

    @Test
    fun everyLanguageWordsTheWelcomeSetting() {
        assertTranslated(
            "settings_welcome_title",
            "settings_welcome_off", "settings_welcome_on_timeout", "settings_welcome_before_request",
            "settings_welcome_off_desc", "settings_welcome_on_timeout_desc", "settings_welcome_before_request_desc"
        )
    }

    /** It takes ten when the cluster is greeted, so the description names no figure. */
    @Test
    fun noLanguagePromisesFiveSecondsForTheBlindProjection() {
        for ((dir, strings) in everyLanguage()) {
            val description = strings.getValue("settings_project_without_grant_desc")
            assertFalse("$dir: $description", '5' in description)
        }
    }

    /** The rider of a four-way pad hears where to press, and nobody hears a raw placeholder. */
    @Test
    fun everyHelpNamesTheButtonsOfTheHandlebar() {
        for ((dir, strings) in everyLanguage()) {
            fun text(id: Int) = strings.getValue(resourceNames().getValue(id))
            val helps = SpeechToken.entries.mapNotNull { it.phrases().help } + SpeechHelp.entries.map { it.string() }
            val functionNames = HandlebarNames.GENERIC.run { listOf(select, back, previous, next) }.map(::text)
            for (names in HandlebarNames.entries) {
                val spoken = names.inOrder.map(::text).toTypedArray()
                for (help in helps.distinct()) {
                    val raw = text(help)
                    val said = String.format(raw, *spoken)
                    assertTrue("$dir: '$said'", '%' !in said && said.isNotBlank())
                    assertTrue("$dir names a function directly: '$raw'", functionNames.none { Regex("\\b$it\\b").containsMatchIn(raw) })
                }
            }
        }
    }

    /** Nobody has checked where the buttons of any other handlebar are, so no phrase may place them. */
    @Test
    fun anUnknownHandlebarNeverHearsADirection() {
        val directions = mapOf(
            "values" to "up|down|left|right|d-pad",
            "values-es" to "arriba|abajo|izquierda|derecha|cruceta",
            "values-fr" to "haut|bas|gauche|droite|croix",
            "values-de" to "hoch|runter|oben|unten|links|rechts|steuerkreuz",
            "values-it" to "su|giù|sinistra|destra|croce",
            "values-pt" to "cima|baixo|esquerda|direita|direcional"
        )
        assertEquals(directions.keys, everyLanguage().keys)
        val offenders = everyLanguage().flatMap { (dir, strings) ->
            fun text(id: Int) = strings.getValue(resourceNames().getValue(id))
            val spoken = HandlebarNames.GENERIC.inOrder.map(::text).toTypedArray()
            val direction = Regex("(?<!\\p{L})(${directions.getValue(dir)})(?!\\p{L})", RegexOption.IGNORE_CASE)
            (SpeechToken.entries.mapNotNull { it.phrases().help } + SpeechHelp.entries.map { it.string() }).distinct()
                .map { String.format(text(it), *spoken) }
                .filter { direction.containsMatchIn(it) }
                .map { "$dir: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    /** SELECT on these entries only opens a page or a menu; what that page does takes another press. */
    @Test
    fun theCarouselDoesNotPromiseWhatTakesASecondPress() {
        val open = mapOf(
            "values" to "open", "values-es" to "abrir", "values-fr" to "ouvrir",
            "values-de" to "öffnen", "values-it" to "aprire", "values-pt" to "abrir"
        )
        val entries = listOf(
            SpeechToken.ROOT_WEATHER_EMPTY, SpeechToken.ROOT_NAVIGATION, SpeechToken.ROOT_NAVIGATION_GUIDING,
            SpeechToken.ROOT_CALL, SpeechToken.ROOT_MESSAGE, SpeechToken.ROOT_MESSAGE_UNREAD, SpeechToken.ROOT_VOLUME, SpeechToken.ROOT_RIDE
        )
        val offenders = everyLanguage().flatMap { (dir, strings) ->
            entries.map { strings.getValue(resourceNames().getValue(it.phrases().help!!)) }
                .filter { !it.contains(open.getValue(dir), ignoreCase = true) }
                .map { "$dir: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    /** About 14 characters a second is an unhurried voice, so this is some 8 seconds. */
    @Test
    fun theWholeMusicPageFitsInEightSeconds() {
        for ((dir, strings) in everyLanguage()) {
            fun text(id: Int) = strings.getValue(resourceNames().getValue(id))
            for (names in HandlebarNames.entries) {
                val spoken = names.inOrder.map(::text).toTypedArray()
                for (id in listOf(SpeechToken.MUSIC_LIVE.phrases().help!!, SpeechHelp.MUSIC_PAUSED.string())) {
                    val page = text(R.string.speech_music_live) + ". " + String.format(text(id), *spoken)
                    assertTrue("$dir: ${page.length} characters: '$page'", page.length <= 112)
                }
            }
        }
    }

    /**
     * `ProjectionBuffer` truncates in silence, so a string one byte over is a word cut in half on
     * the cluster. Weather captions share the line with the temperature: `WeatherPageProvider`
     * paints `"${temperature}${unit} ${caption}"`, and the longest prefix, `-40°C `, is 7 bytes.
     */
    @Test
    fun everyClusterStringFitsItsSlot() {
        val values = valuesByDir()

        // Any entity but the one stringsOf knows would be measured as its escape, not as what reaches the cluster.
        val escaped = values.flatMap { (dir, byName) ->
            byName.filter { (name, text) -> name.startsWith("cluster_") && Regex("&#?\\w+;") in text }.keys.map { "$dir/$it" }
        }
        assertEquals(emptyList<String>(), escaped)

        val breaches = mutableListOf<String>()
        for ((dir, byName) in values) {
            for (token in ClusterToken.entries) {
                val name = resourceNames().getValue(token.string())
                val bytes = byName.getValue(name).toByteArray(Charsets.UTF_8).size
                if (bytes > token.budget.maxBytes) breaches += "$dir/$name: $bytes B > ${token.budget.maxBytes}"
            }
            for (caption in WmoCaption.entries) {
                val name = resourceNames().getValue(caption.string())
                val bytes = byName.getValue(name).toByteArray(Charsets.UTF_8).size + WEATHER_PREFIX_BYTES
                if (bytes > TextBudget.LINE.maxBytes) breaches += "$dir/$name: $bytes B > ${TextBudget.LINE.maxBytes}"
            }
        }
        assertEquals(emptyList<String>(), breaches.sorted())
    }

    /** The rider confirms what the cluster shows, so the phrases the app ships have to fit in it whole. */
    @Test
    fun everyDefaultQuickMessageFitsTheConfirmation() {
        for (file in listOf(base, spanish)) {
            val block = Regex("""<string-array name="default_quick_messages">(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
                .find(file.readText())!!.groupValues[1]
            val phrases = Regex("<item>(.*?)</item>").findAll(block).map { it.groupValues[1].replace("\\'", "'") }.toList()
            assertEquals(4, phrases.size)
            assertEquals(emptyList<String>(), phrases.filter { it.toByteArray().size > TextBudget.LINE.maxBytes })
        }
    }

    /** A plural without `quantity="other"` throws `Resources.NotFoundException` at runtime. */
    @Test
    fun everyPluralDeclaresTheOtherQuantity() {
        val blocks = Regex("""<plurals name="([^"]+)">(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
        val all = listOf(base, spanish).flatMap { file ->
            blocks.findAll(file.readText()).map { file.parentFile!!.name to it }.toList()
        }
        assertTrue("found only ${all.size} plurals", all.size >= 4)
        val offenders = all
            .filterNot { (_, match) -> match.groupValues[2].contains("""quantity="other"""") }
            .map { (dir, match) -> "$dir/${match.groupValues[1]}" }
        assertEquals(emptyList<String>(), offenders.sorted())
    }

    private fun assertParity(prefix: String, floor: Int) {
        val en = names(base).filter { it.startsWith(prefix) }.toSet()
        val es = names(spanish).filter { it.startsWith(prefix) }.toSet()
        assertTrue("found only ${en.size} $prefix strings", en.size >= floor)
        assertEquals("only in English", emptyList<String>(), (en - es).sorted())
        assertEquals("only in Spanish", emptyList<String>(), (es - en).sorted())
    }

    /** Every one of the six languages has its own words for each of [names]. */
    private fun assertTranslated(vararg names: String) {
        val languages = everyLanguage()
        assertEquals(6, languages.size)
        for (name in names) {
            val english = languages.getValue("values")[name]
            for ((dir, strings) in languages) {
                assertFalse("$dir/$name", strings[name].isNullOrBlank())
                if (dir != "values") assertNotEquals("$dir/$name", english, strings[name])
            }
        }
    }

    private fun names(file: File): Set<String> =
        Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(file.readText()).map { it.groupValues[1] }.toSet()

    private fun valuesByDir(): Map<String, Map<String, String>> =
        stringsOf(mapOf("values" to base, "values-es" to spanish))

    private fun everyLanguage(): Map<String, Map<String, String>> =
        stringsOf(
            resDir().listFiles().orEmpty()
                .associate { it.name to File(it, "strings.xml") }
                .filter { (dir, file) -> (dir == "values" || dir.startsWith("values-")) && file.isFile }
        )

    private fun stringsOf(files: Map<String, File>): Map<String, Map<String, String>> =
        files.mapValues { (_, file) ->
            Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(file.readText())
                .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("&amp;", "&") }
        }

    private fun resourceNames(): Map<Int, String> =
        R.string::class.java.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name }

    private fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        const val WEATHER_PREFIX_BYTES = 7
    }
}
