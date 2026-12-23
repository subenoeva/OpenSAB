package com.opensab.app.ui.riding

import android.content.Context
import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.annotation.StringRes
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.debug.DebugNavigationActivity
import com.opensab.app.debug.scenario.NavigationScenario.Step
import com.opensab.app.ui.navigation.OutsideRequest
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Riding mode opening by itself, and the screen it keeps on, in the window of a real activity. */
@RunWith(AndroidJUnit4::class)
class RidingWindowTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var activity: ActivityScenario<DebugNavigationActivity>

    private fun text(@StringRes id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun run(test: () -> Unit) {
        val intent = Intent(ApplicationProvider.getApplicationContext(), DebugNavigationActivity::class.java)
        ActivityScenario.launch<DebugNavigationActivity>(intent).use {
            activity = it
            it.onActivity { shown -> shown.scenario.settings.value = AppSettings(autoOpenRiding = true, keepScreenOnWhileRiding = true) }
            waitUntilFocused()
            test()
        }
    }

    private fun waitUntilFocused() = composeTestRule.waitUntil("The window never got the focus", 5_000) {
        var focused = false
        activity.onActivity { focused = it.hasWindowFocus() }
        focused
    }

    private fun perform(vararg steps: Step) {
        for (step in steps) {
            activity.onActivity { it.scenario.perform(step) }
            composeTestRule.waitForIdle()
        }
    }

    private val closeRiding get() = hasContentDescription(text(R.string.riding_close))

    private fun isRiding(): Boolean {
        composeTestRule.waitForIdle()
        return composeTestRule.onAllNodes(closeRiding).fetchSemanticsNodes().isNotEmpty()
    }

    private fun close() {
        composeTestRule.onNode(closeRiding).performClick()
        composeTestRule.waitUntil("Riding mode did not close", 5_000) { !isRiding() }
    }

    private fun tap(@StringRes id: Int) {
        composeTestRule.onNode(hasText(text(id))).performClick()
        composeTestRule.waitForIdle()
    }

    private fun isKeptOn(): Boolean {
        composeTestRule.waitForIdle()
        var on = false
        activity.onActivity { on = it.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0 }
        return on
    }

    @Test
    fun itOpensOncePerSessionWhateverComesAfter() = run {
        perform(Step.LINK)
        assertFalse("not confirmed", isRiding())
        perform(Step.SHOW)
        assertTrue(isRiding())
        close()
        perform(Step.SHOW, Step.TAKE_BACK, Step.SHOW)
        assertFalse("closed is closed", isRiding())
        activity.recreate()
        waitUntilFocused()
        perform(Step.SHOW)
        assertFalse("nor after a rotation", isRiding())

        perform(Step.LOSE, Step.LINK, Step.SHOW)
        assertTrue("another session", isRiding())
    }

    @Test
    fun itDoesNotInterruptAnotherTabNorComesUpOnTheWayBack() = run {
        perform(Step.LINK)
        tap(R.string.tab_settings)
        perform(Step.SHOW)
        assertFalse(isRiding())
        tap(R.string.tab_bike)
        perform(Step.SHOW)
        assertFalse(isRiding())
    }

    @Test
    fun whatHappensInTheBackgroundStaysThere() = run {
        perform(Step.LINK)
        activity.moveToState(Lifecycle.State.STARTED)
        activity.onActivity { it.scenario.perform(Step.SHOW) }
        activity.moveToState(Lifecycle.State.RESUMED)
        waitUntilFocused()
        perform(Step.SHOW)
        assertFalse(isRiding())
    }

    @Test
    fun aDialogOrSomethingAskedForGoesFirst() = run {
        perform(Step.LINK)
        activity.onActivity { it.scenario.preciseNoticeDue.value = true }
        composeTestRule.waitUntil("The dialog never took the focus", 5_000) {
            var focused = true
            activity.onActivity { focused = it.hasWindowFocus() }
            !focused
        }
        perform(Step.SHOW)
        activity.onActivity { it.scenario.preciseNoticeDue.value = false }
        waitUntilFocused()
        assertFalse("under a dialog", isRiding())

        perform(Step.LOSE, Step.LINK)
        activity.onActivity {
            it.scenario.ask(OutsideRequest.Ride("a"))
            it.scenario.perform(Step.SHOW)
        }
        assertFalse("over a ride", isRiding())
        composeTestRule.onNode(hasText("Ride a")).assertExists()
    }

    @Test
    fun theScreenIsKeptOnOnlyWhileRidingModeIsShown() = run {
        perform(Step.LINK)
        assertFalse("on the dashboard", isKeptOn())
        perform(Step.SHOW)
        assertTrue(isKeptOn())

        activity.moveToState(Lifecycle.State.CREATED)
        assertFalse("stopped", isKeptOnNow())
        activity.moveToState(Lifecycle.State.RESUMED)
        assertTrue("back", isKeptOn())

        perform(Step.LOSE)
        assertFalse("without a motorcycle", isKeptOn())
        perform(Step.LINK)
        assertTrue(isKeptOn())
        activity.onActivity { it.scenario.settings.value = AppSettings(keepScreenOnWhileRiding = false) }
        assertFalse("not wanted", isKeptOn())
        activity.onActivity { it.scenario.settings.value = AppSettings(keepScreenOnWhileRiding = true) }
        assertTrue(isKeptOn())
        close()
        assertFalse("closed", isKeptOn())
    }

    /** A stopped activity draws nothing to wait for. */
    private fun isKeptOnNow(): Boolean {
        var on = true
        activity.onActivity { on = it.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0 }
        return on
    }

    /** The alert keeps the screen on through its own view, whatever the rider chose for riding mode. */
    @Test
    fun theAlertKeepsTheScreenOnByItselfAndUsesTheOpeningUp() = run {
        fun alertKeepsItOn(): Boolean {
            composeTestRule.waitForIdle()
            var on = false
            activity.onActivity { on = it.window.decorView.anyKeepsScreenOn() }
            return on
        }
        perform(Step.LINK, Step.SOS_TEST, Step.SHOW)
        assertTrue(alertKeepsItOn())
        assertFalse("not by the flag of riding mode", isKeptOn())
        activity.onActivity { it.scenario.crash.cancelIfCurrent(it.scenario.crash.alert.value.runId!!, simulationOnly = true) }
        composeTestRule.waitUntil("The alert did not end", 10_000) { !alertKeepsItOn() }
        perform(Step.SHOW)
        assertFalse("the opening went by under it", isRiding())
        assertEquals(false, isKeptOn())
    }

    private fun android.view.View.anyKeepsScreenOn(): Boolean =
        keepScreenOn || (this as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).any { group.getChildAt(it).anyKeepsScreenOn() } } == true
}
