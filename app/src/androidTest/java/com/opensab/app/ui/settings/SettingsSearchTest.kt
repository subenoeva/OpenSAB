package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.source.text.speaking
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.settings.search.MAX_QUERY
import com.opensab.app.ui.settings.search.SEARCH_FIELD_TAG
import com.opensab.app.ui.settings.search.SettingsPlace
import com.opensab.app.ui.settings.search.SettingsSearchEntry
import com.opensab.app.ui.settings.search.searchableSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The search at the top of Settings, in Spanish whatever the language of the device. */
@RunWith(AndroidJUnit4::class)
class SettingsSearchTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val field = hasTestTag(SEARCH_FIELD_TAG)

    private var state by mutableStateOf(everySetting)
    private val asked = mutableListOf<String>()
    private var openSetup by mutableStateOf<(() -> Unit)?>({ asked += "setup" })

    /** A new one is a screen just opened. */
    private var visit by mutableIntStateOf(0)

    private fun text(id: Int, language: String = "es") = app.speaking(Locale.forLanguageTag(language)).getString(id)

    private fun result(entry: SettingsSearchEntry, language: String = "es", subtitle: String? = null) =
        searchResult(entry, state.knownVehicles.size, language, subtitle)

    private var language by mutableStateOf("es")
    private var height by mutableStateOf(6000.dp)

    @Composable
    private fun Screen(initialSubScreen: SettingsSubScreen? = null, onExitSubScreen: (() -> Unit)? = null) {
        DeviceConfigurationOverride(
            DeviceConfigurationOverride.ForcedSize(DpSize(411.dp, height)) then
                DeviceConfigurationOverride.Locales(LocaleList(language))
        ) {
            OpenSABTheme {
                key(visit) {
                    SettingsScreen(
                        state = state,
                        onIntent = { if (it != SettingsUiIntent.RefreshPermissions) asked += it.toString() },
                        initialSubScreen = initialSubScreen,
                        onExitSubScreen = onExitSubScreen,
                        onOpenUpdates = { asked += "updates" },
                        onOpenBackup = { asked += "backup" },
                        onOpenSetup = openSetup,
                        gpxRoute = { GpxRouteSection(GpxRouteUiState(), PreciseLocationNeed.NONE, {}, {}, {}) },
                    )
                }
            }
        }
    }

    private fun show(initialSubScreen: SettingsSubScreen? = null, onExitSubScreen: (() -> Unit)? = null) =
        composeTestRule.setContent { Screen(initialSubScreen, onExitSubScreen) }

    private fun search(query: String) {
        composeTestRule.onNode(field).performTextReplacement(query)
        composeTestRule.waitForIdle()
    }

    private fun goBack() {
        Espresso.closeSoftKeyboard()
        Espresso.pressBackUnconditionally()
        composeTestRule.waitForIdle()
    }

    /** Far down the results of a letter that most settings have, on a screen the size of a phone. */
    private fun searchFarDown() {
        search("a")
        Espresso.closeSoftKeyboard()
        composeTestRule.scrollToResult(SettingsSearchEntry.RESET_ALL)
        assertStillFarDown()
    }

    private fun assertStillFarDown() {
        composeTestRule.waitForIdle()
        assertEquals("a", typed())
        composeTestRule.onNode(result(SettingsSearchEntry.RESET_ALL)).assertIsDisplayed()
        assertFalse("It went back to the first one", isShown(result(SettingsSearchEntry.PAGE_AUDIO)))
    }

    private fun typed() = composeTestRule.onNode(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun isShown(matcher: SemanticsMatcher, unmerged: Boolean = false) =
        composeTestRule.onAllNodes(matcher, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun assertIndexIsShown() =
        composeTestRule.onNode(hasText(text(R.string.settings_hub_group_system))).assertExists()

    /** The titles of the rows, from top to bottom. */
    private fun rows(): List<String> =
        composeTestRule.onAllNodes(hasClickAction() and !field).fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }

    @Test
    fun whatIsTypedTakesThePlaceOfTheIndex() {
        show()
        composeTestRule.onNode(field).assertIsNotFocused()
        assertIndexIsShown()
        val clear = hasContentDescription(text(R.string.settings_search_clear))
        composeTestRule.onNode(clear).assertDoesNotExist()

        search("volumen")
        composeTestRule.onNode(result(SettingsSearchEntry.HANDLEBAR_VOLUME)).assertExists()
        composeTestRule.onNode(result(SettingsSearchEntry.SOUND_CUES_LOUDNESS)).assertExists()
        assertEquals(2, rows().size)
        composeTestRule.onNode(hasText(text(R.string.settings_hub_group_system))).assertDoesNotExist()

        composeTestRule.onNode(clear).performClick()
        assertIndexIsShown()
        assertEquals("", typed())
        composeTestRule.onNode(clear).assertDoesNotExist()
    }

    @Test
    fun aSearchWithNoWordsLeavesTheIndex() {
        show()
        search("  ")
        assertIndexIsShown()
        composeTestRule.onNode(hasContentDescription(text(R.string.settings_search_clear))).assertExists()
    }

    @Test
    fun nothingFoundIsSaid() {
        show()
        search("zzz")
        composeTestRule.onNode(hasText(text(R.string.settings_search_empty)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeTestRule.onNode(hasText(text(R.string.settings_search_empty_desc))).assertExists()
    }

    @Test
    fun everyPageOpensFromItsResult() {
        show()
        val outside = mapOf(
            SettingsPlace.PERMISSIONS to SettingsUiIntent.OpenPermissions.toString(),
            SettingsPlace.RIDE_LOG to SettingsUiIntent.OpenRideLog.toString(),
            SettingsPlace.MAINTENANCE to SettingsUiIntent.OpenMaintenance.toString(),
            SettingsPlace.SETUP to "setup",
            SettingsPlace.BACKUP to "backup",
            SettingsPlace.UPDATES to "updates",
        )
        for (place in SettingsPlace.entries) {
            composeTestRule.runOnIdle {
                asked.clear()
                visit++
            }
            search(text(place.title))
            composeTestRule.onNode(result(SettingsSearchEntry.valueOf("PAGE_${place.name}"))).performClick()
            composeTestRule.waitForIdle()

            when (place) {
                in outside -> assertEquals(listOf(outside.getValue(place)), asked)
                SettingsPlace.ABOUT -> {
                    // The sheet is a window of its own, which speaks the language of the device.
                    val credits = R.string.settings_credits_title
                    composeTestRule.waitUntil("No credits", 5_000) {
                        isShown(hasText(text(credits)) or hasText(app.getString(credits)))
                    }
                }
                else -> {
                    composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).assertExists()
                    composeTestRule.onNode(field).assertDoesNotExist()
                    assertTrue("$place has another title", isShown(hasText(text(place.title))))
                    assertEquals(emptyList<String>(), asked)
                }
            }
        }
    }

    @Test
    fun everySettingIsOnThePageItsResultOpens() {
        val pages = SettingsSubScreen.entries.map { it.titleRes }
        val settings = SettingsSearchEntry.entries.filter { !it.name.startsWith("PAGE_") && it.place.title in pages }
        assertEquals(56, settings.size)
        val titles = searchableSettings(state.knownVehicles.size) { text(it) }.associate { it.entry to it.title }
        show()

        val missing = settings.filterNot { entry ->
            composeTestRule.runOnIdle { visit++ }
            search(titles.getValue(entry))
            composeTestRule.onNode(result(entry)).performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNode(field and hasText(titles.getValue(entry))).assertDoesNotExist()
            composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).assertExists()
            isShown(hasText(titles.getValue(entry)), unmerged = true)
        }
        assertEquals(emptyList<SettingsSearchEntry>(), missing)
    }

    @Test
    fun openingAResultChangesNothing() {
        show()
        search("restablecer")
        composeTestRule.onNode(result(SettingsSearchEntry.RESET_ALL)).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).assertExists()
        composeTestRule.onNode(hasText(text(R.string.settings_verbose_logging_title))).assertExists()
        composeTestRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(emptyList<String>(), asked)
    }

    /** It never shows the index, so it has nothing to search from, not even on its way out. */
    @Test
    fun theAssistantForAiHasNoSearch() {
        show(initialSubScreen = SettingsSubScreen.LOCAL_AI, onExitSubScreen = { asked += "exit" })
        composeTestRule.onNode(field).assertDoesNotExist()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).performClick()
        repeat(4) {
            composeTestRule.mainClock.advanceTimeByFrame()
            composeTestRule.onNode(field).assertDoesNotExist()
        }
        assertEquals(listOf("exit"), asked)
    }

    @Test
    fun theAssistantIsOffWhileTheMotorcycleIsLinked() {
        show()
        search("asistente")
        composeTestRule.onNode(result(SettingsSearchEntry.PAGE_SETUP)).assertIsEnabled()

        composeTestRule.runOnIdle { openSetup = null }
        composeTestRule.onNode(result(SettingsSearchEntry.PAGE_SETUP)).assertDoesNotExist()
        val linked = composeTestRule.onNode(
            result(SettingsSearchEntry.PAGE_SETUP, subtitle = text(R.string.setup_settings_linked))
        )
        linked.assertIsNotEnabled()
        linked.performClick()
        composeTestRule.waitForIdle()
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aLongPasteIsCut() {
        show()
        search("musica\n".repeat(60))
        assertEquals(MAX_QUERY, typed().length)
        assertTrue(rows().isNotEmpty() || isShown(hasText(text(R.string.settings_search_empty))))
    }

    @Test
    fun whatIsNoLongerThereLeavesTheResults() {
        show()
        search("sesiones")
        fun titles(vararg entries: SettingsSearchEntry) = entries.map { text(it.title) }
        assertEquals(
            titles(
                SettingsSearchEntry.JOURNAL_ENABLED,
                SettingsSearchEntry.SESSIONS,
                SettingsSearchEntry.RIDE_MERGE,
                SettingsSearchEntry.PAGE_ADVANCED,
                SettingsSearchEntry.JOURNAL_LIMIT,
            ),
            rows(),
        )

        composeTestRule.runOnIdle { state = state.copy(journal = null) }
        composeTestRule.waitForIdle()
        assertEquals(titles(SettingsSearchEntry.RIDE_MERGE, SettingsSearchEntry.PAGE_ADVANCED), rows())
    }

    @Test
    fun backFromAPageLeadsToTheResultsAndThenToTheIndex() {
        height = 700.dp
        show()
        searchFarDown()
        composeTestRule.onNode(result(SettingsSearchEntry.RESET_ALL)).performClick()
        composeTestRule.onNode(field).assertDoesNotExist()

        goBack()
        assertStillFarDown()

        goBack()
        assertEquals("", typed())
        composeTestRule.onNode(hasText(text(R.string.settings_hub_group_bike))).assertExists()
    }

    @Test
    fun theArrowOfAPageLeadsToTheResultsToo() {
        height = 700.dp
        show()
        searchFarDown()
        composeTestRule.onNode(result(SettingsSearchEntry.RESET_ALL)).performClick()
        composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).performClick()
        assertStillFarDown()
    }

    @Test
    fun theSearchOutlivesTheActivity() {
        height = 700.dp
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Screen() }
        searchFarDown()

        restoration.emulateSavedInstanceStateRestore()
        assertStillFarDown()
    }

    /** Android makes the activity again to change its language. */
    @Test
    fun aNewLanguageKeepsWhatWasTyped() {
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Screen() }
        search("menu")

        composeTestRule.runOnIdle { language = "de" }
        restoration.emulateSavedInstanceStateRestore()
        assertEquals("menu", typed())
        composeTestRule.onNode(result(SettingsSearchEntry.MUSIC_AUTO_RETURN, "de")).assertExists()
    }

    @Test
    fun theResultsFollowTheLanguageWithTheSearchWritten() {
        fun speak(tag: String) {
            composeTestRule.runOnIdle { language = tag }
            composeTestRule.waitForIdle()
        }
        show()
        search("musica")
        composeTestRule.onNode(result(SettingsSearchEntry.FAVORITE_PLAYER)).assertExists()

        search("menu")
        composeTestRule.onNode(result(SettingsSearchEntry.MUSIC_AUTO_RETURN)).assertExists()
        speak("de")
        assertEquals("menu", typed())
        composeTestRule.onNode(result(SettingsSearchEntry.MUSIC_AUTO_RETURN, "de")).assertExists()
        composeTestRule.onNode(result(SettingsSearchEntry.MUSIC_AUTO_RETURN)).assertDoesNotExist()

        speak("es")
        search("idioma")
        composeTestRule.onNode(result(SettingsSearchEntry.CLUSTER_LANGUAGE)).assertExists()
        speak("de")
        composeTestRule.onNode(hasText(text(R.string.settings_search_empty, "de"))).assertExists()
        speak("es")
        composeTestRule.onNode(result(SettingsSearchEntry.CLUSTER_LANGUAGE)).assertExists()
    }
}

/**
 * Leaves [entry] right under the search field. performScrollToNode may leave it behind the field instead, as
 * the list goes on under there, and then a tap on the row lands on the field.
 */
internal fun ComposeTestRule.scrollToResult(entry: SettingsSearchEntry) {
    onNode(hasScrollToNodeAction()).performScrollToKey(entry.name)
    waitForIdle()
}

/** Nothing of what Settings can show is hidden. */
internal val everySetting: SettingsUiState =
    SettingsScreenPreviewProvider().values.maxBy { it.knownVehicles.size }.let {
        it.copy(
            settings = it.settings.copy(quickMessagesEnabled = true),
            journal = JournalSettingsUi(usedBytes = 1_000_000, limitMb = 50, overLimit = false),
        )
    }

/**
 * The row of [entry] among the results. The title alone is also the path of others, and what was typed.
 * [subtitle] is what the row says under its title when that is not the path.
 */
internal fun searchResult(
    entry: SettingsSearchEntry,
    motorcycles: Int,
    language: String = "es",
    subtitle: String? = null,
): SemanticsMatcher {
    val resources = ApplicationProvider.getApplicationContext<Context>().speaking(Locale.forLanguageTag(language)).resources
    val setting = searchableSettings(motorcycles) { resources.getString(it) }.single { it.entry == entry }
    return hasText(setting.title) and hasText(subtitle ?: setting.path) and hasClickAction() and !hasSetTextAction()
}
