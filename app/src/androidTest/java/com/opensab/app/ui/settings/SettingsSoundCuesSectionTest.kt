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
import com.opensab.domain.audio.CueLoudness
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsSoundCuesSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var settings by mutableStateOf(AppSettings())

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun section() = composeTestRule.setContent {
        Column {
            SoundCuesSection(settings, onIntent = { settings = (it as SettingsUiIntent.UpdateSettings).transform(settings) })
        }
    }

    @Test
    fun louderCuesChangeNothingElse() {
        section()
        composeTestRule.onNodeWithText(text(R.string.settings_sound_cues_loudness_loud)).assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertEquals(AppSettings(soundCueLoudness = CueLoudness.LOUD), settings) }
    }

    @Test
    fun withNoCuesThereIsNoLoudnessToChoose() {
        settings = AppSettings(soundCuesEnabled = false)
        section()
        composeTestRule.onNodeWithText(text(R.string.settings_sound_cues_loudness_title)).assertDoesNotExist()
    }
}
