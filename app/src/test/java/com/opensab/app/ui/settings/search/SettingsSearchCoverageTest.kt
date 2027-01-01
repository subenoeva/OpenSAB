package com.opensab.app.ui.settings.search

import com.opensab.app.ui.settings.texts
import com.opensab.domain.settings.Tunable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catalogue against the code of the screens, both ways: a new row has to be indexed or left out on
 * purpose, and a row that goes takes its entry with it. A row drawn by hand whose string does not end
 * in `_title` is the one thing it cannot discover.
 */
class SettingsSearchCoverageTest {

    private val files = SettingsSource.files()
    private val onScreen = files.values.flatMap { SettingsSource.titles(it) + SettingsSource.rows(it) }.toSet()
    private val indexed = SettingsSearchEntry.entries
        .flatMap { listOfNotNull(it.title, it.section) + it.more }
        .map(SettingsStrings::nameOf).toSet()

    /** Names rather than entries, so one that is missing is a failure that says which. */
    private val names = ROWS.values.flatten() + TUNABLES.keys + BY_HAND.keys

    /** Null for a name that is not in the catalogue, which the caller reports. */
    private fun entry(name: String): SettingsSearchEntry? = SettingsSearchEntry.entries.firstOrNull { it.name == name }

    @Test
    fun aRowIsTheFirstStringOfItsOwnArguments() {
        assertEquals(
            listOf("a_title"),
            SettingsSource.rows("SettingsSwitchItem(\n title = stringResource(R.string.a_title),\n subtitle = stringResource(R.string.a_desc))"),
        )
        assertEquals(listOf("b"), SettingsSource.rows("Group(null) { SwitchRow(stringResource(R.string.b), on) }"))
        assertEquals(
            emptyList<String>(),
            SettingsSource.rows("internal fun SettingsActionItem(title: String) = Text(stringResource(R.string.c))"),
        )
    }

    /** The theme is in the row and in the dialog of another file; the riding profile, in the same file. */
    @Test
    fun aTitleLeftInADialogIsNoRow() {
        val dialog = "SelectionDialog(title = stringResource(R.string.settings_theme_title))\n" +
            "AlertDialog(title = { Text(stringResource(R.string.riding_profile_title)) })"
        assertEquals(emptyList<String>(), SettingsSource.rows(dialog))
        assertEquals(setOf("settings_theme_title", "riding_profile_title"), SettingsSource.titles(dialog))
    }

    @Test
    fun everyRowOfTheScreensIsIndexedOrLeftOutOnPurpose() {
        assertTrue("Read ${files.size} files", files.size >= 30)
        assertTrue("Read ${onScreen.size} strings", onScreen.size >= 100)
        assertEquals(emptyList<String>(), (onScreen - indexed - LEFT_OUT.keys).sorted())
    }

    @Test
    fun nothingIsLeftOutThatTheScreensNoLongerHave() {
        assertEquals("no longer on any screen", emptySet<String>(), LEFT_OUT.keys - onScreen)
        assertEquals("indexed after all", emptySet<String>(), LEFT_OUT.keys intersect indexed)
    }

    @Test
    fun everyEntrySaysWhereItsRowIs() {
        assertEquals(21, ROWS.size)
        assertEquals(71, ROWS.values.flatten().size)
        assertEquals(3, TUNABLES.size)
        assertEquals(11, BY_HAND.size)
        assertEquals(85, names.size)
        assertEquals(emptyMap<String, Int>(), names.groupingBy { it }.eachCount().filterValues { it > 1 })
        assertEquals(names.toSet(), SettingsSearchEntry.entries.map { it.name }.toSet())
    }

    /** In its own file: the title of a row that is gone may still be in a dialog. */
    @Test
    fun everyEntryStillHasItsRowWhereItWas() {
        val gone = ROWS.flatMap { (file, rows) ->
            val inFile = SettingsSource.rows(files.getValue(file))
            rows.filter { name -> entry(name)?.let { SettingsStrings.nameOf(it.title) in inFile } != true }.map { "$it in $file" }
        } + TUNABLES.filterNot { (name, origin) ->
            val (file, tunable) = origin
            "SettingsTunableItem(Tunable.${tunable.name}" in files.getValue(file) && tunable.texts().title == entry(name)?.title
        }.map { (name, origin) -> "$name in ${origin.first}" } + BY_HAND.filterNot { (name, origin) ->
            val (file, expression) = origin
            val title = entry(name)?.let { SettingsStrings.nameOf(it.title) }
            expression in files.getValue(file) && "R.string.$title)" in expression
        }.map { (name, origin) -> "$name in ${origin.first}" }
        assertEquals(emptyList<String>(), gone)
    }

    @Test
    fun everyTunableIsIndexed() {
        val titles = SettingsSearchEntry.entries.map { it.title }
        assertEquals(emptyList<Tunable>(), Tunable.entries.filterNot { it.texts().title in titles })
    }

    private companion object {
        /** The entries whose row is one of the shared components, by the file that draws it. */
        val ROWS: Map<String, List<String>> = mapOf(
            "SettingsScreen.kt" to listOf(
                "PAGE_BIKE", "PAGE_DISPLAY", "PAGE_RIDE_LOG", "PAGE_MAINTENANCE", "PAGE_AUDIO", "PAGE_CALLS",
                "PAGE_NAVIGATION", "PAGE_SAFETY", "PAGE_GARAGE", "PAGE_SETUP", "PAGE_LOCAL_AI", "PAGE_ADVANCED",
                "PAGE_BACKUP", "PAGE_UPDATES", "PAGE_ABOUT",
            ),
            "SettingsPairedVehiclesSection.kt" to listOf("PAIRED_MOTORCYCLES"),
            "SettingsConnectivitySection.kt" to listOf("AUTO_CONNECT", "AUTO_DISCONNECT"),
            "RidingProfileSection.kt" to listOf("RIDING_PROFILE"),
            "SettingsTimeSection.kt" to listOf("CLOCK_SYNC"),
            "SettingsDisplaySection.kt" to listOf(
                "KEEP_SCREEN_ON", "SHOW_ON_LOCK_SCREEN", "CLUSTER_MENU", "CLUSTER_LANGUAGE", "HOLD_DOWN", "THEME",
            ),
            "SettingsMusicSection.kt" to listOf(
                "FAVORITE_PLAYER", "COLD_START_CONTENT", "AUTO_RESUME", "AUTO_PAUSE", "HANDLEBAR_VOLUME", "MUTE_ACTION",
            ),
            "SettingsSoundCuesSection.kt" to listOf("SOUND_CUES", "SOUND_CUES_LOUDNESS"),
            "SettingsVoiceSection.kt" to listOf("VOICE_VERBOSITY", "VOICE_MENUS"),
            "SettingsCallsSection.kt" to listOf("INBOUND_CALLS"),
            "SettingsMessagesSection.kt" to listOf(
                "INBOUND_MESSAGES", "QUICK_REPLIES", "QUICK_MESSAGES", "QUICK_MESSAGE_PHRASES",
            ),
            "SettingsNavigationSection.kt" to listOf("INTERCEPT_GPS", "NAV_STRIP"),
            "GpxRouteSection.kt" to listOf("GPX_ROUTE"),
            "SettingsWeatherSection.kt" to listOf("TEMPERATURE_UNIT"),
            "SettingsAiSection.kt" to listOf("AI_ENABLE", "AI_SUMMARY", "AI_REPLIES", "AI_RIDES"),
            "SettingsSafetySection.kt" to listOf("CRASH_DETECTION", "CRASH_SIMULATION"),
            "SettingsGarageSection.kt" to listOf("GARAGE_PROMPTS", "GARAGE_IN_MENU", "GARAGE_ACTIONS"),
            "SettingsJournalSection.kt" to listOf("JOURNAL_ENABLED"),
            "SettingsAboutSection.kt" to listOf(
                "VERBOSE_LOGGING", "SAB_MODE_REREQUEST", "PROJECT_WITHOUT_GRANT", "WELCOME", "RESET_KEYS", "RESET_ALL",
            ),
            "RideSettingsScreen.kt" to listOf(
                "RIDE_RECORDING", "RIDE_GPS_RATE", "RIDE_MERGE", "RIDE_SAVED_NOTICE", "RIDE_RETENTION", "RIDE_UNITS",
                "RIDE_STREET_MAP",
            ),
            "BackupScreen.kt" to listOf("BACKUP_EXPORT", "BACKUP_RESTORE", "BACKUP_GPX"),
        )

        /** The entries whose row is a tunable, which takes its title from [texts]. */
        val TUNABLES: Map<String, Pair<String, Tunable>> = mapOf(
            "SAB_MODE_WAIT" to ("SettingsConnectivitySection.kt" to Tunable.SAB_MODE_WAIT),
            "REPLY_LINGER" to ("SettingsMessagesSection.kt" to Tunable.REPLY_SENT_LINGER),
            "WEATHER_REFRESH" to ("SettingsWeatherSection.kt" to Tunable.WEATHER_REFRESH),
        )

        /** The entries whose row is drawn by hand, with what draws its title. */
        val BY_HAND: Map<String, Pair<String, String>> = mapOf(
            "PAGE_PERMISSIONS" to
                ("SettingsPermissionsSection.kt" to "title = stringResource(R.string.settings_category_permissions)"),
            "SESSIONS" to ("SettingsJournalSection.kt" to "text = stringResource(R.string.settings_journal_open)"),
            "RIDE_EXPORT_TRIM" to ("RideSettingsScreen.kt" to "Text(stringResource(R.string.settings_rides_trim)"),
            "RIDE_PRIVATE_ZONES" to ("RideSettingsScreen.kt" to "Text(stringResource(R.string.settings_rides_zones)"),
            "RIDE_DELETE_ALL" to ("RideSettingsScreen.kt" to "stringResource(R.string.settings_rides_delete_all)"),
            "SOS_CONTACT_NAME" to
                ("SettingsSafetySection.kt" to "label = { Text(stringResource(R.string.settings_safety_contact_name_label)) }"),
            "SOS_CONTACT_PHONE" to
                ("SettingsSafetySection.kt" to "label = { Text(stringResource(R.string.settings_safety_contact_phone_label)) }"),
            "MUSIC_AUTO_RETURN" to
                ("SettingsMusicSection.kt" to "text = stringResource(R.string.settings_music_auto_return_title)"),
            "JOURNAL_LIMIT" to ("SettingsJournalSection.kt" to "text = stringResource(R.string.settings_journal_limit_title)"),
            "CRASH_SENSITIVITY" to
                ("SettingsSafetySection.kt" to "text = stringResource(R.string.settings_safety_sensitivity_title)"),
            "CRASH_COUNTDOWN" to
                ("SettingsSafetySection.kt" to "text = stringResource(R.string.settings_safety_countdown_title)"),
        )

        /** What the screens have and a search must not find, with the reason. */
        val LEFT_OUT: Map<String, String> = mapOf(
            "dialog_forget_vehicle_title" to "a dialog",
            "dialog_reset_defaults_title" to "a dialog",
            "dialog_reset_keys_title" to "a dialog",
            "settings_ai_delete_confirm_title" to "a dialog",
            "settings_ai_metered_title" to "a dialog",
            "settings_rides_delete_all_confirm_title" to "a dialog",
            "settings_rides_retention_confirm_title" to "a dialog",
            "vehicle_profile_title" to "a dialog",
            "call_answer_blocked_title" to "a notice",
            "settings_safety_battery_title" to "a notice",
            "settings_safety_no_place_title" to "a notice",
            "settings_safety_rough_place_title" to "a notice",
            "settings_cold_start_test_title" to "only in debug builds",
            "settings_title" to "the title of the screen",
            "settings_credits_title" to "the title of a sheet",
        )
    }
}
