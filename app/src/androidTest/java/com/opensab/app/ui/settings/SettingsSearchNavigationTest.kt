package com.opensab.app.ui.settings

import android.content.Context
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.intl.LocaleList
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.source.text.speaking
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.navigation.AppNavigator
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.navigation.TabAction
import com.opensab.app.ui.navigation.TabBadges
import com.opensab.app.ui.navigation.TabsDisplay
import com.opensab.app.ui.navigation.TopLevelTab
import com.opensab.app.ui.navigation.rememberAppNavigator
import com.opensab.app.ui.settings.search.SEARCH_FIELD_TAG
import com.opensab.app.ui.settings.search.SettingsSearchEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The search inside the tabs of the app, which have a back of their own. */
@RunWith(AndroidJUnit4::class)
class SettingsSearchNavigationTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val field = hasTestTag(SEARCH_FIELD_TAG)
    private lateinit var navigator: AppNavigator
    private var exits = 0

    private fun text(id: Int) =
        ApplicationProvider.getApplicationContext<Context>().speaking(Locale.forLanguageTag("es")).getString(id)

    private fun result(entry: SettingsSearchEntry) = searchResult(entry, everySetting.knownVehicles.size)

    @Before
    fun openSettings() {
        composeTestRule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("es"))) {
                OpenSABTheme {
                    val shown = rememberAppNavigator(AppRoute.Scan, remember { mutableStateOf(false) }) { exits++ }
                    navigator = shown
                    TabsDisplay(shown, TabBadges(linked = false, recording = false), screens(shown), Modifier.fillMaxSize())
                }
            }
        }
        dispatch(TabAction.Select(TopLevelTab.SETTINGS))
    }

    private fun screens(navigator: AppNavigator): (AppRoute) -> NavEntry<AppRoute> =
        entryProvider(fallback = { route -> NavEntry(route) { Text(route.toString()) } }) {
            entry<AppRoute.Settings> {
                SettingsScreen(
                    state = everySetting,
                    onIntent = { if (it == SettingsUiIntent.OpenRideLog) navigator.dispatch(TabAction.Push(AppRoute.RideSettings)) },
                    onOpenBackup = { navigator.dispatch(TabAction.Push(AppRoute.Backup)) },
                    onOpenSetup = navigator::openSetup,
                )
            }
            // Taken up again at its second step, as the assistant does.
            entry<AppRoute.Setup> {
                var step by rememberSaveable { mutableIntStateOf(2) }
                BackHandler { if (step > 1) step-- else navigator.dispatch(TabAction.Close(AppRoute.Setup)) }
                Text("Step $step")
            }
        }

    private fun dispatch(action: TabAction) {
        composeTestRule.runOnUiThread { navigator.dispatch(action) }
        composeTestRule.waitForIdle()
    }

    private fun search(query: String) {
        composeTestRule.onNode(field).performTextReplacement(query)
        Espresso.closeSoftKeyboard()
        composeTestRule.waitForIdle()
    }

    private fun open(entry: SettingsSearchEntry) {
        composeTestRule.onNode(result(entry)).performClick()
        composeTestRule.waitForIdle()
    }

    private fun goBack() {
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun typed() = composeTestRule.onNode(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun assertIndexIsShown() {
        assertEquals("", typed())
        composeTestRule.onNode(hasText(text(R.string.settings_hub_group_bike))).assertExists()
        assertEquals(TopLevelTab.SETTINGS, navigator.tabs.active)
    }

    private fun assertMenuIsFound() {
        assertEquals("menu", typed())
        composeTestRule.onNode(result(SettingsSearchEntry.CLUSTER_MENU)).assertIsDisplayed()
        assertEquals(TopLevelTab.SETTINGS, navigator.tabs.active)
    }

    @Test
    fun backClearsTheSearchBeforeItLeavesTheTab() {
        search("menu")
        assertMenuIsFound()

        goBack()
        assertIndexIsShown()
        goBack()
        assertEquals(TopLevelTab.MOTO, navigator.tabs.active)
        assertEquals(0, exits)
    }

    @Test
    fun aBackGestureClearsTheSearchOnlyIfItEnds() {
        search("menu")
        fun gesture(end: (ComponentActivity) -> Unit) {
            composeTestRule.runOnUiThread {
                val dispatcher = composeTestRule.activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(200f, 500f, 0.6f, BackEventCompat.EDGE_LEFT))
            }
            composeTestRule.waitForIdle()
            composeTestRule.runOnUiThread { end(composeTestRule.activity) }
            composeTestRule.waitForIdle()
        }

        gesture { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        assertMenuIsFound()
        gesture { it.onBackPressedDispatcher.onBackPressed() }
        assertIndexIsShown()
    }

    /** Opens [entry] among the results of [query], and comes back to the same row in the same place. */
    private fun assertBackLeadsToTheRow(query: String, entry: SettingsSearchEntry, isFarDown: Boolean, assertOpen: () -> Unit) {
        val row = composeTestRule.onNode(result(entry))
        val first = composeTestRule.onNode(result(SettingsSearchEntry.PAGE_AUDIO))
        search(query)
        composeTestRule.scrollToResult(entry)
        val top = row.fetchSemanticsNode().boundsInRoot.top
        val fieldBottom = composeTestRule.onNode(field).fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("$entry is behind the search field", top >= fieldBottom)
        if (isFarDown) first.assertDoesNotExist()

        row.performClick()
        composeTestRule.waitForIdle()
        assertOpen()
        goBack()

        assertEquals(query, typed())
        row.assertIsDisplayed()
        assertEquals("$entry moved", top, row.fetchSemanticsNode().boundsInRoot.top, 1f)
        if (isFarDown) first.assertDoesNotExist()
        goBack()
        assertIndexIsShown()
    }

    @Test
    fun backFromARouteLeadsToTheResults() {
        assertBackLeadsToTheRow("a", SettingsSearchEntry.PAGE_BACKUP, isFarDown = true) {
            assertEquals(AppRoute.Backup, navigator.tabs.current.last())
        }
        assertBackLeadsToTheRow("rutas", SettingsSearchEntry.PAGE_RIDE_LOG, isFarDown = false) {
            assertEquals(AppRoute.RideSettings, navigator.tabs.current.last())
        }
        assertBackLeadsToTheRow("a", SettingsSearchEntry.RESET_ALL, isFarDown = true) {
            composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).assertExists()
            assertTrue(composeTestRule.onAllNodes(hasText(text(R.string.settings_hub_advanced_title))).fetchSemanticsNodes().isNotEmpty())
            assertEquals(listOf<AppRoute>(AppRoute.Settings), navigator.tabs.current)
        }
    }

    @Test
    fun theAssistantGoesBackStepByStepAndThenToTheResults() {
        search("asistente")
        open(SettingsSearchEntry.PAGE_SETUP)
        composeTestRule.onNode(hasText("Step 2")).assertExists()

        goBack()
        composeTestRule.onNode(hasText("Step 1")).assertExists()
        assertEquals(AppRoute.Setup, navigator.tabs.current.last())

        goBack()
        assertEquals("asistente", typed())
        composeTestRule.onNode(result(SettingsSearchEntry.PAGE_SETUP)).assertIsDisplayed()
    }

    @Test
    fun anotherTabKeepsTheSearch() {
        search("menu")
        dispatch(TabAction.Select(TopLevelTab.RIDES))
        composeTestRule.onNode(field).assertDoesNotExist()

        dispatch(TabAction.Select(TopLevelTab.SETTINGS))
        assertMenuIsFound()
    }

    @Test
    fun twoQuickTapsOpenOnePage() {
        val query = text(R.string.backup_title)
        search(query)
        composeTestRule.onNode(result(SettingsSearchEntry.PAGE_BACKUP)).performTouchInput {
            click()
            click()
        }
        composeTestRule.waitForIdle()
        assertEquals(listOf(AppRoute.Settings, AppRoute.Backup), navigator.tabs.current)

        goBack()
        assertEquals(query, typed())
        composeTestRule.onNode(result(SettingsSearchEntry.PAGE_BACKUP)).assertIsDisplayed()
    }
}
