package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.MessagePreviewMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsBottomStripTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val ignoring = AppSettings(inboundMessageMode = InboundMessageMode.IGNORE)
    private var settings by mutableStateOf(ignoring)
    private val intents = mutableListOf<SettingsUiIntent>()

    private fun show(initial: AppSettings) {
        settings = initial
        composeTestRule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) { BottomStripSection(settings, onIntent = { intents += it }) }
        }
    }

    private fun onText(id: Int) = composeTestRule.onNodeWithText(app.getString(id))

    /** What touching [id] makes of the settings. It is the only thing it asks for. */
    private fun choose(id: Int): AppSettings {
        intents.clear()
        onText(id).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        return (intents.single() as SettingsUiIntent.UpdateSettings).transform(settings)
    }

    @Test
    fun everythingStartsOff() {
        show(ignoring)
        onText(R.string.settings_strip_message_off_desc).assertExists()
        composeTestRule.onAllNodes(isToggleable() and isOff()).assertCountEquals(2)
    }

    @Test
    fun aModeWithItsOwnPageSaysThePreviewIsNotUsed() {
        show(ignoring)
        for (mode in listOf(InboundMessageMode.PROMPT, InboundMessageMode.READ_DIRECTLY)) {
            settings = AppSettings(inboundMessageMode = mode)
            composeTestRule.waitForIdle()
            onText(R.string.settings_strip_message_unused).assertExists()
            assertEquals(
                settings.copy(messagePreviewMode = MessagePreviewMode.SENDER), choose(R.string.settings_strip_message_sender)
            )
        }
    }

    @Test
    fun eachControlChangesItsOwn() {
        show(ignoring)
        assertEquals(ignoring.copy(messagePreviewMode = MessagePreviewMode.SENDER), choose(R.string.settings_strip_message_sender))
        assertEquals(
            ignoring.copy(messagePreviewMode = MessagePreviewMode.SENDER_AND_TEXT), choose(R.string.settings_strip_message_text)
        )
        assertEquals(ignoring.copy(nowPlayingStrip = true), choose(R.string.settings_strip_music_title))
        assertEquals(ignoring.copy(rideSummaryStrip = true), choose(R.string.settings_strip_ride_title))
    }
}
