package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.VoiceVerbosity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsVoiceSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var settings by mutableStateOf(AppSettings())

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun section() = composeTestRule.setContent {
        Column {
            VoiceSection(settings, onIntent = { settings = (it as SettingsUiIntent.UpdateSettings).transform(settings) })
        }
    }

    @Test
    fun quietMenusChangeNothingElse() {
        section()
        composeTestRule.onNodeWithText(text(R.string.settings_voice_menus_title)).assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertEquals(AppSettings(readMenusAloud = false), settings) }
    }

    @Test
    fun withNoVoiceThereAreNoMenusToSilence() {
        settings = AppSettings(voiceVerbosity = VoiceVerbosity.NONE)
        section()
        composeTestRule.onNodeWithText(text(R.string.settings_voice_menus_title)).assertDoesNotExist()
    }
}
