package com.opensab.app.ui.setup

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The pages of the assistant with nothing behind them: no settings are written and Android is asked for nothing. */
@RunWith(AndroidJUnit4::class)
class SetupScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var state by mutableStateOf(SetupState.start(AppSettings(), missing = PermissionId.entries.toSet()))
    private var fontScale by mutableStateOf(1f)
    private val others = mutableListOf<SetupUiIntent>()

    private fun text(@StringRes id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)
    private fun button(@StringRes id: Int) = composeTestRule.onNode(hasText(text(id)) and hasClickAction())
    private fun isShown(@StringRes id: Int) = composeTestRule.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()

    private fun show() = composeTestRule.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            OpenSABTheme { SetupScreen(state, emptyList(), ::receive) }
        }
    }

    private fun receive(intent: SetupUiIntent) {
        when (intent) {
            is SetupUiIntent.Edit -> state = state.edit(intent.change)
            is SetupUiIntent.ChooseProfile -> state = state.choose(intent.profile)
            is SetupUiIntent.ChooseVoice -> state = state.choose(intent.voice)
            is SetupUiIntent.Next -> state = state.next()
            is SetupUiIntent.Back -> state = state.back()
            is SetupUiIntent.GoTo -> state = state.open(intent.step)
            else -> others += intent
        }
    }

    @Test
    fun everyPageSaysWhatItIsAndGoesOnAlsoWithTheLargestText() {
        show()
        for (scale in listOf(1f, 2f)) {
            composeTestRule.runOnIdle {
                fontScale = scale
                state = state.copy(page = 0)
            }
            button(R.string.setup_not_now).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            button(R.string.setup_start).performClick()
            for ((index, step) in state.steps.withIndex()) {
                composeTestRule.onNode(hasText(text(step.question)) and isHeading()).assertExists()
                composeTestRule.onNodeWithText(text(R.string.setup_step, index + 1, state.steps.size)).assertIsDisplayed()
                button(R.string.setup_later).assertIsDisplayed()
                button(R.string.setup_next).assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp).performClick()
            }
            button(R.string.setup_finish).assertIsDisplayed().performClick()
            assertEquals(SetupUiIntent.Finish, others.last())
        }
        assertEquals("and nothing was changed", AppSettings(), state.saved)
    }

    @Test
    fun aPermissionIsAskedForByItsButtonAndItsRefusalIsTold() {
        show()
        composeTestRule.runOnIdle { state = state.open(SetupStep.CALLS) }
        button(R.string.setup_allow_answering).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf<SetupUiIntent>(SetupUiIntent.Ask(SetupAsk.ANSWERING)), others)

        composeTestRule.runOnIdle { state = state.answer(SetupAsk.ANSWERING, isGranted = false) }
        composeTestRule.onNodeWithText(text(R.string.setup_cost_answering)).performScrollTo().assertIsDisplayed()
        button(R.string.setup_next).assertIsDisplayed().assertIsEnabled()

        composeTestRule.runOnIdle { state = state.copy(missing = emptySet()).answer(SetupAsk.ANSWERING, isGranted = true) }
        composeTestRule.onNode(hasContentDescription(text(R.string.setup_allowed))).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun crashDetectionAsksForNothingUntilItIsTurnedOn() {
        show()
        composeTestRule.runOnIdle { state = state.open(SetupStep.CRASH) }
        assertFalse(isShown(R.string.setup_contact_phone))
        assertFalse(isShown(R.string.setup_allow_sos))

        composeTestRule.onNodeWithText(text(R.string.setup_crash)).performScrollTo().performClick()
        button(R.string.setup_allow_sos).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.setup_contact_phone)).performScrollTo().performTextInput("112")
        composeTestRule.runOnIdle { assertEquals("112", state.draft.safety.emergencyContactPhone) }

        button(R.string.setup_next).performClick()
        composeTestRule.onNodeWithText(text(R.string.setup_cost_sos)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSummaryOfAPhoneWithEverythingSaysWhoIsTold() {
        val safety = CrashAlertSettings(enabled = true, emergencyContactName = "Ana", emergencyContactPhone = "112")
        state = SetupState.start(AppSettings(safety = safety), missing = emptySet())
        show()
        while (!state.isSummary) button(if (state.page == 0) R.string.setup_start else R.string.setup_next).performClick()
        composeTestRule.onNodeWithText(text(R.string.setup_ready)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.setup_sum_crash_on, "Ana")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theDashIsReadOutWhole() {
        show()
        val onTheDash = SemanticsMatcher("describes the dash") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { it.startsWith(text(R.string.setup_dash_description, "")) } == true
        }
        composeTestRule.onNode(onTheDash).assertExists()
        composeTestRule.runOnIdle { state = state.open(SetupStep.CRASH).edit { it.copy(safety = it.safety.copy(enabled = true)) } }
        val countdown = "${text(R.string.cluster_crash_title)}, ${text(R.string.cluster_crash_cancel)}, 30 s"
        composeTestRule.onNode(hasContentDescription(text(R.string.setup_dash_description, countdown))).assertExists()
    }

    @Test
    fun aProfileIsChosenAndTheSummaryLeadsBackToIt() {
        show()
        composeTestRule.runOnIdle { state = state.open(SetupStep.PHONE) }
        button(R.string.setup_pocket).performScrollTo().performClick()
        assertEquals(RidingProfile.POCKET, state.draft.ridingProfile)
        while (!state.isSummary) button(R.string.setup_next).performClick()

        button(R.string.setup_name_phone).performScrollTo().performClick()
        composeTestRule.runOnIdle { assertEquals(SetupStep.PHONE, state.step) }
    }
}
