package com.opensab.app.ui.settings

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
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
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SettingsSafetySectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val runId = AlertRunId("shown")

    @Test
    fun navigatingToSafetyAndTappingSimulateEmitsSimulateIntent() {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_safety_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        val simulateLabel = context.getString(R.string.settings_safety_simulate_button)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(simulateLabel))
        composeTestRule.onNodeWithText(simulateLabel).assertIsDisplayed().performClick()

        assertTrue(intents.any { it is SettingsUiIntent.SimulateCrashAlert })
    }

    @Test
    fun aPlaceTheSosWouldNotGiveIsSaidInTheHubAndInTheScreenWithoutStoppingTheTest() {
        val safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222")
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    settings = AppSettings(safety = safety),
                    smsAllowed = true,
                    sosLocationGaps = listOf(SosLocationGap.TURNED_OFF, SosLocationGap.APPROXIMATE),
                ),
                onIntent = {},
            )
        }

        val hubLine = context.getString(R.string.settings_hub_safety_no_place)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubLine))
        composeTestRule.onNodeWithText(hubLine).performClick()

        for (text in listOf(R.string.settings_safety_location_off, R.string.settings_safety_turn_on_location, R.string.settings_safety_rough_place_title)) {
            composeTestRule.onNodeWithText(context.getString(text)).performScrollTo().assertIsDisplayed()
        }
        composeTestRule.onNodeWithText(context.getString(R.string.settings_safety_simulate_button)).performScrollTo().assertIsEnabled()
    }

    /** With nobody to alert, a notice about the place that said the SMS is sent would deny the one above it. */
    @Test
    fun aMissingContactAndAMissingPlaceAreSaidTogetherAndAgree() {
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    settings = AppSettings(safety = CrashAlertSettings(enabled = true)),
                    smsAllowed = true,
                    sosLocationGaps = listOf(SosLocationGap.TURNED_OFF),
                ),
                onIntent = {},
            )
        }

        val hubLine = context.getString(R.string.settings_hub_safety_no_contact)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubLine))
        composeTestRule.onNodeWithText(hubLine).performClick()

        for (text in listOf(R.string.settings_safety_problem_contact, R.string.settings_safety_no_place_title, R.string.settings_safety_location_off)) {
            composeTestRule.onNodeWithText(context.getString(text), substring = true).performScrollTo().assertIsDisplayed()
        }
        val promises = mapOf("en" to "still", "es" to "igual", "fr" to "quand même", "de" to "trotzdem", "it" to "comunque", "pt" to "na mesma")
        for ((language, promise) in promises) {
            val translated = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) })
            for (text in listOf(R.string.settings_safety_location_off, R.string.settings_safety_location_denied)) {
                assertFalse(translated.getString(text), promise in translated.getString(text))
            }
        }
    }

    /** What keeps the SOS from being sent stays on top, in its own colours. */
    @Test
    fun theBatteryNoticeGoesBelowWhatStopsTheSos() {
        val shown = mutableStateOf(SettingsUiState(settings = AppSettings(safety = CrashAlertSettings(enabled = true)), batteryRestricted = true))
        composeTestRule.setContent { Column { SafetySection(state = shown.value, onIntent = {}, contact = MutableStateFlow(SosContact())) } }

        val notice = composeTestRule.onNodeWithText(context.getString(R.string.settings_safety_battery_title))
        val problem = composeTestRule.onNodeWithText(context.getString(R.string.settings_safety_problem_sms))
        composeTestRule.onNodeWithText(context.getString(R.string.settings_safety_battery_action)).assertIsEnabled()
        assertTrue(problem.fetchSemanticsNode().positionInRoot.y < notice.fetchSemanticsNode().positionInRoot.y)

        shown.value = shown.value.copy(batteryRestricted = false)
        notice.assertDoesNotExist()
        shown.value = SettingsUiState(batteryRestricted = true)
        notice.assertDoesNotExist()
    }

    @Test
    fun eachNoticeHasItsOwnWayOut() {
        val taps = mutableListOf<String>()
        composeTestRule.setContent {
            Column {
                SosLocationNotices(SosLocationGap.entries - SosLocationGap.APPROXIMATE, isBlocked = false, onAllow = { taps += "allow" }, onTurnOn = { taps += "on" })
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.rides_precise_allow)).performClick()
        composeTestRule.onNodeWithText(context.getString(R.string.settings_safety_turn_on_location)).performClick()

        assertEquals(listOf("allow", "on"), taps)
    }

    @Test
    fun realCountdownShowsRealCancelLabelAndEmitsCancelCrashAlert() {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    crashAlert = AlertSnapshot(runId, CrashAlertState.Countdown(secondsRemaining = 12, isSimulation = false))
                ),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_safety_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        val realCancelLabel = context.getString(R.string.settings_safety_cancel_real_countdown, 12)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(realCancelLabel))
        composeTestRule.onNodeWithText(realCancelLabel).assertIsDisplayed().performClick()

        assertTrue(SettingsUiIntent.CancelCrashAlert(runId) in intents)
    }

    @Test
    fun simulatedCountdownShowsSimulatedCancelLabelAndEmitsCancelSimulatedCrashAlert() {
        val intents = mutableListOf<SettingsUiIntent>()
        composeTestRule.setContent {
            SettingsScreen(
                state = SettingsUiState(
                    crashAlert = AlertSnapshot(runId, CrashAlertState.Countdown(secondsRemaining = 9, isSimulation = true))
                ),
                onIntent = { intents += it },
            )
        }

        val hubTitle = context.getString(R.string.settings_hub_safety_title)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(hubTitle))
        composeTestRule.onNodeWithText(hubTitle).performClick()

        val simCancelLabel = context.getString(R.string.settings_safety_cancel_countdown, 9)
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(simCancelLabel))
        composeTestRule.onNodeWithText(simCancelLabel).assertIsDisplayed().performClick()

        assertTrue(SettingsUiIntent.CancelSimulatedCrashAlert(runId) in intents)
    }
}
