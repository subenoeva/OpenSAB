package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** Types in the real fields over settings that take their time to save and to come back. */
@RunWith(AndroidJUnit4::class)
class SosContactTypingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private class SlowSettings : SettingsRepository {
        val saved = MutableStateFlow(AppSettings(safety = CrashAlertSettings(emergencyContactPhone = "111")))
        private val turn = Mutex()
        @Volatile var isFull = false
        override val settingsFlow: Flow<AppSettings> = saved.onEach { delay(30) }
        override suspend fun getSettings(): AppSettings = saved.value
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = turn.withLock {
            delay(40)
            if (isFull) throw IOException("Disk full")
            saved.value = transform(saved.value)
        }
        override suspend fun resetToDefaults() = updateSettings { AppSettings() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = SlowSettings()
    private val editor = SosContactEditor(settings, scope)
    private var screen by mutableIntStateOf(0)

    private val phone = composeTestRule.onNode(
        hasSetTextAction() and hasText(ApplicationProvider.getApplicationContext<Context>().getString(R.string.settings_safety_contact_phone_label))
    )

    @Before
    fun open() {
        composeTestRule.setContent {
            val saved by settings.settingsFlow.collectAsState(settings.saved.value)
            key(screen) {
                Column {
                    SafetySection(
                        state = SettingsUiState(settings = saved),
                        onIntent = { intent ->
                            when (intent) {
                                is SettingsUiIntent.EditSosContactName -> editor.editName(intent.name)
                                is SettingsUiIntent.EditSosContactPhone -> editor.editPhone(intent.phone)
                                else -> Unit
                            }
                        },
                        contact = editor.contact,
                    )
                }
            }
        }
        composeTestRule.waitUntil { editor.contact.value != null }
    }

    @After
    fun close() = scope.cancel()

    private fun shown(): String = phone.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun assertShownAndSaved(number: String) {
        assertEquals(number, shown())
        composeTestRule.waitUntil(5_000) { settings.saved.value.safety.emergencyContactPhone == number }
        Thread.sleep(200) // What was still on its way back has arrived.
        composeTestRule.waitForIdle()
        assertEquals(number, shown())
    }

    @Test
    fun everyDigitTypedIsShownAndSaved() {
        phone.performTextReplacement("")
        for (digit in "600000000123456789600000000") phone.performTextInput(digit.toString())
        assertShownAndSaved("600000000123456789600000000")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theMiddleCanBePastedOverErasedAndTypedInto() {
        phone.performTextReplacement("600123456")
        phone.performTextInputSelection(TextRange(3))
        for (digit in "789") phone.performTextInput(digit.toString())
        assertEquals("600789123456", shown())
        phone.performTextInputSelection(TextRange(0, 6))
        phone.performTextInput("+34")
        phone.performTextInput("5")
        assertShownAndSaved("+345123456")
    }

    @Test
    fun theScreenDrawnAgainRightAfterTypingHasIt() {
        phone.performTextReplacement("600000000")
        composeTestRule.runOnIdle { screen++ }
        assertShownAndSaved("600000000")
    }

    @Test
    fun aNumberThatIsNotSavedSaysSoUntilItIs() {
        val notice = ApplicationProvider.getApplicationContext<Context>().getString(R.string.settings_safety_contact_phone_late)
        settings.isFull = true
        phone.performTextReplacement("600000000")
        composeTestRule.waitUntil(5_000) { composeTestRule.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("600000000", shown())
        settings.isFull = false
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText(notice).fetchSemanticsNodes().isEmpty() }
        assertShownAndSaved("600000000")
    }
}
