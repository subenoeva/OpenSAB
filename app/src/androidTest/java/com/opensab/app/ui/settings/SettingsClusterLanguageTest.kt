package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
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
    private var state by mutableStateOf(SettingsUiState())

    private fun show(page: SettingsSubScreen) = composeTestRule.setContent {
        SettingsScreen(
            state,
            onIntent = { if (it is SettingsUiIntent.UpdateSettings) state = state.copy(settings = it.transform(state.settings)) },
            initialSubScreen = page,
        )
    }

    private fun inDialog(text: String) = composeTestRule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun aLanguageIsChosenByItsOwnNameAndUndone() {
        val follow = app.getString(R.string.settings_cluster_language_app)
        show(SettingsSubScreen.DISPLAY_AND_CLUSTER)

        composeTestRule.onNodeWithText(follow).performScrollTo().performClick()
        inDialog("Italiano").performClick()
        assertEquals("it", state.settings.clusterLanguageTag)

        composeTestRule.onNodeWithText("Italiano").performScrollTo().performClick()
        inDialog(follow).performClick()
        assertEquals(null, state.settings.clusterLanguageTag)
        composeTestRule.onNodeWithText(follow).assertExists()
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
