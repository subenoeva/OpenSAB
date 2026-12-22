package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsGarageSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun navigatingToGarageShowsConfiguredActionAndTriggersTestIntent() {
        val intents = mutableListOf<SettingsUiIntent>()
        val action = GarageAction(id = "g1", name = "Home Garage", url = "https://ha.local/webhook")
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    settings = AppSettings(
                        garage = GarageSettings(enabled = true, actions = listOf(action))
                    )
                ),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_garage_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        composeTestRule.onNodeWithText("Home Garage").performScrollTo().assertIsDisplayed()
        composeTestRule
            .onNodeWithText(context.getString(R.string.settings_garage_test_button))
            .performScrollTo()
            .performClick()

        assertTrue(intents.any { it is SettingsUiIntent.TestGarageAction && it.action.id == "g1" })
    }
}
