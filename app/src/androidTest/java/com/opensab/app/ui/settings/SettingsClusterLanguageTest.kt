package com.opensab.app.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.source.text.AppLanguageState
import com.opensab.app.source.text.speaking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SettingsClusterLanguageTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private var state by mutableStateOf(SettingsUiState(appLanguage = appLanguage(chosen = null)))
    private val appLanguagesChosen = mutableListOf<String?>()

    private fun appLanguage(chosen: String?, isSelectable: Boolean = true) =
        AppLanguageState(isSelectable, chosen, listOf(Locale.ENGLISH), Locale.ENGLISH)

    private fun show(page: SettingsSubScreen) = composeTestRule.setContent {
        SettingsScreen(
            state,
            onIntent = {
                when (it) {
                    is SettingsUiIntent.UpdateSettings -> state = state.copy(settings = it.transform(state.settings))
                    is SettingsUiIntent.SetAppLanguage -> appLanguagesChosen += it.tag
                    else -> Unit
                }
            },
            initialSubScreen = page,
        )
    }

    private fun inDialog(text: String) = composeTestRule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    /** By its title: the theme follows the system too, and two rows can have the same language. */
    private fun row(@StringRes title: Int) = composeTestRule.onNode(hasText(app.getString(title)) and hasClickAction()).performScrollTo()

    private fun assertRow(@StringRes title: Int, value: String) {
        row(title).assert(hasText(value))
    }

    @Test
    fun theThreeLanguagesFollowOneAnother() {
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        assertRow(R.string.settings_app_language_title, app.getString(R.string.settings_app_language_system))
        assertRow(R.string.settings_cluster_language_title, app.getString(R.string.settings_cluster_language_app))
        assertRow(R.string.settings_voice_language_title, app.getString(R.string.settings_voice_language_cluster))
        val tops = listOf(R.string.settings_app_language_title, R.string.settings_cluster_language_title, R.string.settings_voice_language_title)
            .map { composeTestRule.onNodeWithText(app.getString(it)).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun aLanguageIsChosenByItsOwnNameAndUndone() {
        val follow = app.getString(R.string.settings_cluster_language_app)
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        row(R.string.settings_cluster_language_title).performClick()
        inDialog("Italiano").performClick()
        assertEquals("it", state.settings.clusterLanguageTag)
        assertRow(R.string.settings_cluster_language_title, "Italiano")

        row(R.string.settings_cluster_language_title).performClick()
        inDialog(follow).performClick()
        assertEquals(null, state.settings.clusterLanguageTag)
        assertRow(R.string.settings_cluster_language_title, follow)
    }

    @Test
    fun theVoiceIsChosenByItsOwnNameAndUndone() {
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        row(R.string.settings_voice_language_title).performClick()
        inDialog("Deutsch").performClick()
        assertEquals("de", state.settings.voiceLanguageTag)
        assertEquals(null, state.settings.clusterLanguageTag)

        row(R.string.settings_voice_language_title).performClick()
        inDialog(app.getString(R.string.settings_voice_language_cluster)).performClick()
        assertEquals(null, state.settings.voiceLanguageTag)
    }

    /** Android makes the activity again right after it, and an open dialog would come back with it. */
    @Test
    fun theLanguageOfTheAppClosesItsDialogFirst() {
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        row(R.string.settings_app_language_title).performClick()
        inDialog("Italiano").performClick()

        composeTestRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf<String?>("it"), appLanguagesChosen)
    }

    @Test
    fun aRegionalLanguageIsMarkedAndAnUnknownOneIsNamed() {
        state = state.copy(appLanguage = appLanguage("pt-BR"))
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        assertRow(R.string.settings_app_language_title, "Português")
        row(R.string.settings_app_language_title).performClick()
        inDialog("Português").assertIsSelected()
        inDialog(app.getString(R.string.dialog_action_cancel)).performClick()

        state = state.copy(appLanguage = appLanguage("ja"))
        assertRow(R.string.settings_app_language_title, "日本語")
        row(R.string.settings_app_language_title).performClick()
        composeTestRule.onAllNodes(isSelected() and hasAnyAncestor(isDialog())).assertCountEquals(0)
    }

    @Test
    fun beforeAndroid13TheRowSaysWhy() {
        state = state.copy(appLanguage = appLanguage(chosen = null, isSelectable = false))
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        row(R.string.settings_app_language_title).assertIsNotEnabled()
            .assert(hasText(app.getString(R.string.settings_app_language_unsupported)))
        row(R.string.settings_cluster_language_title).assertIsEnabled()
        row(R.string.settings_voice_language_title).assertIsEnabled()
    }

    /** The rider edits what the cluster is offering, so the form cannot be in another language. */
    @Test
    fun theRepliesAreEditedInTheLanguageOfTheCluster() {
        state = state.copy(settings = state.settings.copy(clusterLanguageTag = "it"))
        show(SettingsSubScreen.CALLS_AND_MESSAGES)

        composeTestRule.onNodeWithText(app.getString(R.string.settings_quick_replies_title)).performScrollTo().performClick()
        inDialog(app.speaking(Locale.ITALIAN).resources.getStringArray(R.array.default_quick_replies).first()).assertExists()
    }
}
