package com.opensab.app.ui.riding

import android.content.Context
import android.content.Intent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.annotation.StringRes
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
import com.opensab.domain.settings.AppSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The menu coming and going by itself, and the screen it keeps on, in the window of a real activity. */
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
            it.onActivity { shown -> shown.scenario.settings.value = AppSettings(keepScreenOnWhileRiding = true) }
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

    private fun isShown(text: String): Boolean {
        composeTestRule.waitForIdle()
        return composeTestRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    /** An entry that only the menu draws. */
    private fun isMenuShown() = isShown("Weather")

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
    fun theMenuComesAndGoesWithTheMotorcycle() = run {
        assertFalse(isMenuShown())
        perform(Step.LINK)
        assertTrue("nothing to touch", isMenuShown())
        activity.recreate()
        assertTrue("after a rotation", isMenuShown())
        perform(Step.LOSE)
        assertFalse("it would look alive", isMenuShown())
        perform(Step.LINK)
        assertTrue("and back by itself", isMenuShown())
    }

    @Test
    fun whoIsInAnotherTabIsLeftThereAndFindsItOnComingBack() = run {
        tap(R.string.tab_settings)
        perform(Step.LINK)
        assertFalse(isMenuShown())
        assertTrue(isShown("Every setting"))
        tap(R.string.tab_bike)
        assertTrue(isMenuShown())
    }

    @Test
    fun whatNobodyAskedForDoesNotCoverTheMenu() = run {
        val notice = text(R.string.rides_precise_notice_title)
        perform(Step.LINK)
        activity.onActivity { it.scenario.preciseNoticeDue.value = true }
        assertFalse(isShown(notice))
        tap(R.string.tab_rides)
        assertTrue("where it covers nothing", isShown(notice))
    }

    @Test
    fun theScreenIsKeptOnOnlyWithTheMenuInSight() = run {
        assertFalse("no motorcycle", isKeptOn())
        perform(Step.LINK)
        assertTrue(isKeptOn())
        tap(R.string.tab_settings)
        assertFalse("another tab", isKeptOn())
        tap(R.string.tab_bike)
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
    }

    /** A stopped activity draws nothing to wait for. */
    private fun isKeptOnNow(): Boolean {
        var on = true
        activity.onActivity { on = it.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0 }
        return on
    }

    /** The alert keeps the screen on through its own view, whatever the rider chose for the menu. */
    @Test
    fun theAlertKeepsTheScreenOnByItself() = run {
        fun alertKeepsItOn(): Boolean {
            composeTestRule.waitForIdle()
            var on = false
            activity.onActivity { on = it.window.decorView.anyKeepsScreenOn() }
            return on
        }
        activity.onActivity { it.scenario.settings.value = AppSettings(keepScreenOnWhileRiding = false) }
        perform(Step.LINK, Step.SOS_TEST, Step.SHOW)
        assertTrue(alertKeepsItOn())
        assertFalse("not by the flag of the menu", isKeptOn())
        activity.onActivity { it.scenario.crash.cancelIfCurrent(it.scenario.crash.alert.value.runId!!, simulationOnly = true) }
        composeTestRule.waitUntil("The alert did not end", 10_000) { !alertKeepsItOn() }
        assertTrue("and the menu is there", isMenuShown())
    }

    private fun android.view.View.anyKeepsScreenOn(): Boolean =
        keepScreenOn || (this as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).any { group.getChildAt(it).anyKeepsScreenOn() } } == true
}
