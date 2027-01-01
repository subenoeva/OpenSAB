package com.opensab.app.ui.settings

import android.content.Context
import android.text.format.Formatter
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.source.ai.ActiveModelDescriptor
import com.opensab.app.source.ai.ImportedModel
import com.opensab.app.source.ai.LocalModels
import com.opensab.app.source.ai.ModelImportState
import com.opensab.app.source.ai.ModelOperation
import com.opensab.app.source.ai.ModelSlot
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.AiSettings
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SettingsAiSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val official = descriptor("OpenSAB Assist 0.5B")
    private val approved = ImportedModel("a", descriptor("approved.litertlm"))
    private val candidate = ImportedModel("b", descriptor("candidate.litertlm"))

    private fun descriptor(name: String) = ActiveModelDescriptor(File(name), name, 310L * 1024L * 1024L, generation = 1L)

    /** How many times the file picker was asked for. */
    private var picks = 0

    private fun string(id: Int, vararg arguments: Any): String = context.getString(id, *arguments)

    /** Opens the card of local models straight away, and returns what it asks for. */
    private fun show(models: LocalModels, state: SettingsUiState = SettingsUiState()): List<SettingsUiIntent> {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = state.copy(aiModels = models),
                onIntent = { intents += it },
                initialSubScreen = SettingsSubScreen.LOCAL_AI,
                onPickAiModel = { picks++ },
            )
        }
        return intents
    }

    @Test
    fun onlyOneModelSaysItIsInUse() {
        show(LocalModels(official, approved, candidate, ModelSlot.IMPORTED))

        val inUse = context.getString(R.string.settings_ai_in_use)
        composeTestRule.onAllNodesWithText("· $inUse", substring = true).assertCountEquals(1)
        composeTestRule.onAllNodesWithText(context.getString(R.string.settings_ai_use_button)).assertCountEquals(2)
    }

    @Test
    fun aPendingModelOffersToBeTested() {
        val intents = show(LocalModels(candidate = candidate))

        composeTestRule.onNodeWithText(context.getString(R.string.settings_ai_pending), substring = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_ai_use_button)).performScrollTo().performClick()

        assertTrue(SettingsUiIntent.UseAiModel(ModelSlot.IMPORTED, "b") in intents)
    }

    @Test
    fun anUnsupportedPhoneCanStillDeleteItsModel() {
        val intents = show(
            LocalModels(official = official, active = ModelSlot.OFFICIAL),
            SettingsUiState(aiModelState = AiModelState.UnsupportedDevice),
        )

        val deleteThis = context.getString(R.string.settings_ai_delete_named, official.displayName)
        composeTestRule.onNodeWithContentDescription(deleteThis).performScrollTo().performClick()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_ai_delete_button)).performClick()

        assertTrue(SettingsUiIntent.DeleteAiModel(ModelSlot.OFFICIAL) in intents)
    }

    @Test
    fun importOpensThePicker() {
        show(LocalModels())

        composeTestRule.onNodeWithText(string(R.string.settings_ai_import_button)).performScrollTo().performClick()

        assertEquals(1, picks)
    }

    private fun importOver(models: LocalModels, warning: String) {
        show(models)

        composeTestRule.onNodeWithText(string(R.string.settings_ai_import_button)).performScrollTo().performClick()
        composeTestRule.onNodeWithText(warning).assertIsDisplayed()
        assertEquals(0, picks)

        composeTestRule.onNodeWithText(string(R.string.settings_ai_import_replace_confirm)).performClick()
        assertEquals(1, picks)
    }

    @Test
    fun importingOverAnApprovedModelSaysItStaysUntilTheNewOneWorks() = importOver(
        LocalModels(approved = approved, active = ModelSlot.IMPORTED),
        string(R.string.settings_ai_import_replace_body, "approved.litertlm"),
    )

    @Test
    fun importingOverAPendingModelSaysItIsDeletedEitherWay() = importOver(
        LocalModels(approved = approved, candidate = candidate, active = ModelSlot.IMPORTED),
        string(R.string.settings_ai_import_replace_pending_body, "candidate.litertlm"),
    )

    @Test
    fun aConnectedBikeDisablesImportAndSaysWhy() {
        show(LocalModels(), SettingsUiState(aiChangesBlocked = true))

        composeTestRule.onNodeWithText(string(R.string.settings_ai_import_button)).performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText(string(R.string.settings_ai_change_blocked)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aRunningCopyShowsItsProgressAndCanBeCancelled() {
        val intents = show(
            LocalModels(),
            SettingsUiState(
                aiOperation = ModelOperation.IMPORTING,
                aiImportState = ModelImportState.Copying(bytesCopied = 100_000_000L, totalBytes = 300_000_000L),
            ),
        )

        val progress = string(
            R.string.settings_ai_import_progress,
            Formatter.formatShortFileSize(context, 100_000_000L),
            Formatter.formatShortFileSize(context, 300_000_000L),
        )
        composeTestRule.onNodeWithText(progress).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(string(R.string.dialog_action_cancel)).performScrollTo().performClick()

        assertTrue(SettingsUiIntent.CancelAiModelImport in intents)
    }

    @Test
    fun navigatingToLocalAiWithoutModelShowsEnableAndDownloadAction() {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(aiModelState = AiModelState.NotInstalled),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_ai_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        val expectedSize = Formatter.formatShortFileSize(context, AiModelCatalog.ASSIST_MODEL.sizeBytes)
        val downloadLabel = context.getString(R.string.settings_ai_enable_and_download, expectedSize)
        composeTestRule.onNodeWithText(downloadLabel).assertIsDisplayed().performClick()

        assertTrue(intents.any { it is SettingsUiIntent.DownloadAiModel })
    }

    @Test
    fun deletingInstalledModelRequiresConfirmationDialogBeforeEmittingDeleteIntent() {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    settings = AppSettings(ai = AiSettings(enabled = true)),
                    aiModelState = AiModelState.Installed(official.displayName, official.sizeBytes),
                    aiModels = LocalModels(official = official, active = ModelSlot.OFFICIAL),
                ),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_ai_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        val deleteLabel = context.getString(R.string.settings_ai_delete_button)
        val deleteThis = context.getString(R.string.settings_ai_delete_named, official.displayName)
        composeTestRule.onNodeWithContentDescription(deleteThis).performScrollTo().performClick()

        composeTestRule
            .onNodeWithText(context.getString(R.string.settings_ai_delete_confirm_title))
            .assertIsDisplayed()
        assertFalse(intents.any { it is SettingsUiIntent.DeleteAiModel })

        composeTestRule.onNodeWithText(deleteLabel).performClick()
        assertTrue(SettingsUiIntent.DeleteAiModel(ModelSlot.OFFICIAL) in intents)
    }
}
