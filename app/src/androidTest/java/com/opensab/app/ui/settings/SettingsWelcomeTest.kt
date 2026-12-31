package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SabModeWelcome
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsWelcomeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun theDefaultIsExplainedAndCanBeTurnedOff() {
        val emitted = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DiagnosticsSection(
                    settings = AppSettings(),
                    verboseLogging = false,
                    onIntent = { emitted += it },
                    onResetKeys = {},
                    onResetDefaults = {}
                )
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.settings_welcome_on_timeout_desc))
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_welcome_off))
            .performScrollTo().performClick()

        val update = emitted.single() as SettingsUiIntent.UpdateSettings
        assertEquals(SabModeWelcome.OFF, update.transform(AppSettings()).sabModeWelcome)
    }
}
