package com.opensab.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings as a whole: every page can be reached, and says all it has to say however large the letters. */
@RunWith(AndroidJUnit4::class)
class SettingsDestinationsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val full = SettingsScreenPreviewProvider().values.maxBy { it.knownVehicles.size }
        .copy(journal = JournalSettingsUi(usedBytes = 1_000_000, limitMb = 50, overLimit = false))

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test
    fun everyRowOfTheIndexLeadsToItsOwnPlace() {
        val asked = mutableListOf<String>()
        composeTestRule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(411.dp, 2400.dp))) {
                SettingsScreen(
                    full,
                    onIntent = { if (it == SettingsUiIntent.OpenRideLog || it == SettingsUiIntent.OpenMaintenance) asked += it.toString() },
                    onOpenUpdates = { asked += "updates" },
                    onOpenBackup = { asked += "backup" },
                )
            }
        }

        for (page in SettingsSubScreen.entries) {
            composeTestRule.onNode(hasText(text(page.titleRes)) and hasClickAction()).performClick()
            composeTestRule.onNode(hasText(text(R.string.settings_title))).assertDoesNotExist()
            composeTestRule.onNode(hasContentDescription(text(R.string.settings_hub_back))).performClick()
        }
        for (row in listOf(R.string.settings_rides_title, R.string.maintenance_title, R.string.backup_title, R.string.settings_hub_updates_title)) {
            composeTestRule.onNode(hasText(text(row)) and hasClickAction()).performClick()
        }
        composeTestRule.waitForIdle()
        assertEquals(
            listOf(SettingsUiIntent.OpenRideLog.toString(), SettingsUiIntent.OpenMaintenance.toString(), "backup", "updates"),
            asked,
        )
    }

    @Test
    fun nothingIsCutInGermanWithTheLargestLetters() {
        var page by mutableStateOf<SettingsSubScreen?>(null)
        composeTestRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 6000.dp)) then
                    DeviceConfigurationOverride.FontScale(2f) then
                    DeviceConfigurationOverride.Locales(LocaleList("de"))
            ) {
                OpenSABTheme { key(page) { SettingsScreen(full, onIntent = {}, initialSubScreen = page) } }
            }
        }

        val cut = mutableListOf<String>()
        for (shown in listOf(null) + SettingsSubScreen.entries) {
            page = shown
            composeTestRule.waitForIdle()
            composeTestRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes().mapNotNull(::cutText).forEach { cut += "${shown ?: "index"}: $it" }
        }
        assertEquals(emptyList<String>(), cut)
    }

    @Test
    fun nothingFoundOrMissingIsCutInGermanWithTheLargestLetters() {
        composeTestRule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 6000.dp)) then
                    DeviceConfigurationOverride.FontScale(2f) then
                    DeviceConfigurationOverride.Locales(LocaleList("de"))
            ) {
                OpenSABTheme { SettingsScreen(full, onIntent = {}) }
            }
        }

        val cut = mutableListOf<String>()
        for (query in listOf("", "menu", "zzz")) {
            composeTestRule.onNode(hasSetTextAction()).performTextReplacement(query)
            composeTestRule.waitForIdle()
            composeTestRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes().mapNotNull(::cutText).forEach { cut += "\"$query\": $it" }
        }
        assertEquals(emptyList<String>(), cut)
    }

    private fun cutText(node: SemanticsNode): String? {
        val laidOut = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laidOut)
        // Without a width, what came before it in the row left it none.
        val gone = node.boundsInRoot.width < 1f
        return laidOut.firstOrNull { gone || it.multiParagraph.didExceedMaxLines || it.isLineEllipsized(it.lineCount - 1) }
            ?.layoutInput?.text?.text
    }
}
