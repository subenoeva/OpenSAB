package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.VoiceVerbosity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RidingProfileSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var settings by mutableStateOf(AppSettings(permissionsIntroSeen = true))
    private val answers = mutableListOf<RidingProfile?>()

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)
    private fun line(title: Int, before: Int, after: Int) = "• ${text(title)}: ${text(before)} → ${text(after)}"
    private fun inDialog(id: Int) = composeTestRule.onNode(hasText(text(id)) and hasAnyAncestor(isDialog()))

    private fun question() = composeTestRule.setContent {
        RidingProfileDialog(settings, isQuestion = true, onApply = { answers += it }, onDismiss = { answers += null })
    }

    private fun items() = composeTestRule.setContent {
        Column {
            RidingProfileItems(settings, onIntent = { intent ->
                settings = when (intent) {
                    is SettingsUiIntent.ApplyRidingProfile -> RidingProfilePolicy.apply(settings, intent.profile, intent.shown)
                    is SettingsUiIntent.UpdateSettings -> intent.transform(settings)
                    else -> settings
                }
            })
        }
    }

    @Test
    fun theQuestionCanBeSkippedAndNothingIsChosenBeforehand() {
        question()
        composeTestRule.onNodeWithText(text(R.string.riding_profile_apply)).assertIsNotEnabled()
        composeTestRule.onNodeWithText(text(R.string.rides_precise_not_now)).performClick()
        assertEquals(listOf<RidingProfile?>(null), answers)
    }

    @Test
    fun choosingShowsWhatWouldChangeAndOnlyAcceptingDoesIt() {
        question()
        composeTestRule.onNodeWithText(text(R.string.riding_profile_mount)).performClick()
        composeTestRule.onNodeWithText(line(R.string.settings_voice_verbosity_title, R.string.settings_voice_verbosity_advanced_label, R.string.settings_voice_verbosity_standard_label)).performScrollTo().assertIsDisplayed()
        assertEquals(emptyList<RidingProfile?>(), answers)
        composeTestRule.onNodeWithText(text(R.string.riding_profile_apply)).assertIsEnabled().performClick()
        assertEquals(listOf<RidingProfile?>(RidingProfile.MOUNT), answers)
    }

    @Test
    fun whatWasChangedByHandIsShownAndChangedToo() {
        items()
        composeTestRule.onNodeWithText(text(R.string.riding_profile_title)).performClick()
        inDialog(R.string.riding_profile_pocket).performClick()
        composeTestRule.onNodeWithText(line(R.string.settings_keep_screen_on_title, R.string.settings_mode_on, R.string.settings_mode_off)).performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodesWithText(text(R.string.riding_profile_silence_kept)).assertCountEquals(0)
        composeTestRule.runOnIdle { assertEquals("not yet", true, settings.keepScreenOnWhileRiding) }
        inDialog(R.string.riding_profile_apply).performClick()
        composeTestRule.runOnIdle { assertEquals(false, settings.keepScreenOnWhileRiding) }
    }

    @Test
    fun aProfileIsAppliedEditedAndChangedKeepingWhatWasSilenced() {
        items()
        composeTestRule.onNodeWithText(text(R.string.riding_profile_title)).performClick()
        inDialog(R.string.riding_profile_mount).performClick()
        inDialog(R.string.riding_profile_apply).performClick()
        composeTestRule.runOnIdle {
            assertEquals(RidingProfile.MOUNT, settings.ridingProfile)
            assertEquals(true, settings.keepScreenOnWhileRiding)
            settings = settings.copy(voiceVerbosity = VoiceVerbosity.NONE)
        }
        composeTestRule.onNodeWithText(text(R.string.riding_profile_title)).performClick()
        inDialog(R.string.riding_profile_pocket).performClick()
        inDialog(R.string.riding_profile_silence_kept).performScrollTo().assertIsDisplayed()
        inDialog(R.string.riding_profile_apply).performClick()
        composeTestRule.runOnIdle {
            assertEquals(RidingProfile.POCKET, settings.ridingProfile)
            assertEquals(VoiceVerbosity.NONE, settings.voiceVerbosity)
            assertEquals(false, settings.keepScreenOnWhileRiding)
        }
    }
}
