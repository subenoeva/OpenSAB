package com.opensab.app.ui.navigation

import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.annotation.StringRes
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.debug.DebugNavigationActivity
import com.opensab.app.debug.scenario.NavigationScenario.Step
import com.opensab.cluster.safety.CrashAlertState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The navigation the app ships, in an activity of its own, with a motorcycle that comes and goes on cue. */
@RunWith(AndroidJUnit4::class)
class OpenSabNavigationTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var activity: ActivityScenario<DebugNavigationActivity>

    private fun text(@StringRes id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private val openRiding get() = text(R.string.riding_open)
    private val scanning get() = text(R.string.scan_button_start)
    private val noMotorcycle get() = text(R.string.riding_disconnected_title)

    /** An entry of the menu that only riding mode draws. */
    private val menuEntry = "Weather"

    private fun run(test: () -> Unit) {
        val intent = Intent(ApplicationProvider.getApplicationContext(), DebugNavigationActivity::class.java)
        ActivityScenario.launch<DebugNavigationActivity>(intent).use {
            activity = it
            test()
        }
    }

    private fun perform(step: Step) {
        activity.onActivity { it.scenario.perform(step) }
        composeTestRule.waitForIdle()
    }

    private fun notificationAsksFor(ride: String) = notificationsAskFor(OutsideRequest.Ride(ride))

    /** All of them before the screen is drawn again. */
    private fun notificationsAskFor(vararg requests: OutsideRequest) {
        activity.onActivity { it.scenario.ask(*requests) }
        composeTestRule.waitForIdle()
    }

    private fun isShown(text: String) = composeTestRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(text: String) = composeTestRule.waitUntil("Nobody showed: $text", 5_000) { isShown(text) }

    private fun tap(text: String) {
        waitFor(text)
        composeTestRule.onNode(hasText(text) and hasClickAction()).performClick()
        composeTestRule.waitForIdle()
    }

    private fun ride() {
        perform(Step.LINK)
        waitFor(openRiding)
        composeTestRule.onNode(hasText(openRiding) and hasClickAction()).performScrollTo().performClick()
        waitFor(menuEntry)
    }

    private val closeRiding get() = composeTestRule.onNode(hasContentDescription(text(R.string.riding_close)))

    private fun isBarShown() = isShown(text(R.string.tab_settings))

    /** From the scan and from the dashboard, with two quick taps. */
    @Test
    fun theLastRideOpensOnceAndBackLeadsToTheLog() = run {
        for (step in listOf(null, Step.LINK)) {
            step?.let(::perform)
            waitFor("Over the pass")
            composeTestRule.onNode(hasText("Over the pass") and hasClickAction()).performScrollTo().performTouchInput {
                click()
                click()
            }
            waitFor("Ride last")
            tap("Leave last")
            waitFor("Every ride")
            tap(text(R.string.tab_bike))
        }
    }

    @Test
    fun losingTheMotorcycleKeepsRidingModeAndLeavingItLandsOnTheScan() = run {
        ride()
        perform(Step.LOSE)
        waitFor(noMotorcycle)

        activity.recreate()
        waitFor(noMotorcycle)
        assertFalse(isBarShown())

        closeRiding.performClick()
        waitFor(scanning)
        assertFalse(isShown(openRiding))
        assertTrue(isBarShown())
    }

    @Test
    fun theMotorcycleThatCameBackIsTheOneRidingModeLeavesTo() = run {
        ride()
        perform(Step.LOSE)
        waitFor(noMotorcycle)
        perform(Step.LINK)
        waitFor(menuEntry)
        perform(Step.LOSE)
        perform(Step.LINK)

        closeRiding.performClick()
        waitFor(openRiding)
        composeTestRule.waitForIdle()
        assertFalse("A loss that is over must not be obeyed", isShown(scanning))
    }

    /** Both land before the screen is drawn again, which is when the second one is still heard. */
    @Test
    fun twoTapsAtOnceOnTheCrossDoNotLeaveTheApp() = run {
        ride()
        composeTestRule.mainClock.autoAdvance = false
        closeRiding.performTouchInput {
            repeat(2) {
                down(center)
                up()
            }
        }
        composeTestRule.mainClock.autoAdvance = true
        waitFor(openRiding)
        composeTestRule.waitForIdle()

        activity.onActivity { assertFalse("It left the app", it.isFinishing) }
        assertTrue(isShown(openRiding))
    }

    @Test
    fun theBarIsGoneInEveryFrameOfRidingMode() = run {
        perform(Step.LINK)
        waitFor(openRiding)
        composeTestRule.onNode(hasText(openRiding) and hasClickAction()).performScrollTo()
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNode(hasText(openRiding) and hasClickAction()).performClick()

        var framesOfRiding = 0
        repeat(40) {
            composeTestRule.mainClock.advanceTimeByFrame()
            if (isShown(menuEntry)) {
                framesOfRiding++
                assertFalse("Frame $framesOfRiding of riding mode had the bar", isBarShown())
            }
        }
        composeTestRule.mainClock.autoAdvance = true
        assertTrue("Riding mode never came", framesOfRiding > 10)
    }

    @Test
    fun aRideAskedForInRidingModeWaitsAndOpensOnce() = run {
        ride()
        notificationAsksFor("first")
        notificationAsksFor("second")
        activity.recreate()
        waitFor(menuEntry)
        assertFalse(isShown("Ride second"))

        closeRiding.performClick()
        waitFor("Ride second")
        assertFalse(isShown("Ride first"))

        tap("Leave second")
        waitFor("Every ride")
        activity.recreate()
        waitFor("Every ride")
        assertFalse(isShown("Ride second"))
    }

    /** That it waits is not seen from here, because the alert hides it either way: see the policy's test. */
    @Test
    fun aRideAskedForUnderAnAlertIsThereWhenItEnds() = run {
        perform(Step.SOS_TEST)
        val cancel = text(R.string.crash_alert_cancel_test)
        waitFor(cancel)
        notificationAsksFor("first")
        assertFalse(isShown("Ride first"))

        tap(cancel)
        waitFor("Ride first")
    }

    @Test
    fun ofTwoThingsAskedForAtOnceTheLastOneOpens() {
        val ride = OutsideRequest.Ride("first")
        val orders = listOf(
            listOf(OutsideRequest.Maintenance, ride) to "Ride first",
            listOf(ride, OutsideRequest.Maintenance) to "The maintenance",
        )
        for ((asked, last) in orders) for (underAnAlert in listOf(true, false)) run {
            if (underAnAlert) {
                perform(Step.SOS_TEST)
                waitFor(text(R.string.crash_alert_cancel_test))
            }
            notificationsAskFor(*asked.toTypedArray())
            if (underAnAlert) tap(text(R.string.crash_alert_cancel_test))

            waitFor(last)
            composeTestRule.waitForIdle()
            assertTrue("$asked, under an alert $underAnAlert", isShown(last))
        }
    }

    /** Asked for in riding mode and under an alert, with the notice due since before. */
    @Test
    fun theNoticeOfPreciseLocationWaitsForTheRideThatOpened() = run {
        val notice = text(R.string.rides_precise_notice_title)
        ride()
        perform(Step.SOS_TEST)
        activity.onActivity { it.scenario.preciseNoticeDue.value = true }
        notificationAsksFor("first")
        tap(text(R.string.crash_alert_cancel_test))
        waitFor(menuEntry)
        assertFalse(isShown(notice))

        closeRiding.performClick()
        waitFor("Ride first")
        composeTestRule.waitForIdle()
        assertFalse("It came up over the ride", isShown(notice))
        activity.recreate()
        waitFor("Ride first")
        assertFalse("It came up over the ride", isShown(notice))

        tap("Leave first")
        waitFor(notice)
        tap(text(R.string.rides_precise_not_now))
        waitFor("Every ride")
        assertFalse(isShown(notice))
    }

    @Test
    fun theAlertCoversEveryDestinationAndGoesBackToIt() = run {
        fun alertOver(screen: String) {
            waitFor(screen)
            perform(Step.SOS)
            val cancel = text(R.string.crash_alert_cancel_sos)
            waitFor(cancel)
            assertFalse("$screen can be reached under the alert", isShown(screen))
            tap(cancel)
            waitFor(screen)
            activity.onActivity { assertEquals(CrashAlertState.Idle, it.scenario.crash.state.value) }
        }

        alertOver(scanning)
        ride()
        alertOver(menuEntry)
        perform(Step.LOSE)
        alertOver(noMotorcycle)
        closeRiding.performClick()
        tap(text(R.string.tab_rides))
        alertOver("Every ride")
        tap("Open first")
        alertOver("Ride first")
        tap(text(R.string.tab_settings))
        tap("Permissions")
        alertOver("The permissions")
    }

    /** Nothing that moves holds it back, and its button is heard from the first moment. */
    @Test
    fun anAlertInTheMiddleOfAChangeOfTabIsThereAtOnce() = run {
        waitFor(scanning)
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.onNode(hasText(text(R.string.tab_rides)) and hasClickAction()).performClick()
        composeTestRule.mainClock.advanceTimeBy(64)
        activity.onActivity { it.scenario.perform(Step.SOS) }
        val cancel = text(R.string.crash_alert_cancel_sos)
        repeat(3) { composeTestRule.mainClock.advanceTimeByFrame() }
        assertTrue(isShown(cancel))
        composeTestRule.onNode(hasText(cancel) and hasClickAction()).performClick()
        composeTestRule.mainClock.autoAdvance = true
        waitFor("Every ride")
        activity.onActivity { assertEquals(CrashAlertState.Idle, it.scenario.crash.state.value) }
    }

    /** The motorcycle is lost in the fall, which is the usual thing, and riding mode was in front. */
    @Test
    fun losingTheMotorcycleUnderTheAlertKeepsRidingMode() = run {
        ride()
        perform(Step.SOS)
        perform(Step.LOSE)
        tap(text(R.string.crash_alert_cancel_sos))

        waitFor(noMotorcycle)
        assertFalse(isBarShown())
    }

    @Test
    fun aBackGestureTheRiderGivesUpChangesNothing() = run {
        tap(text(R.string.tab_rides))
        tap("Open first")
        waitFor("Ride first")
        fun gesture(end: (DebugNavigationActivity) -> Unit) {
            activity.onActivity {
                it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT))
                it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(200f, 500f, 0.6f, BackEventCompat.EDGE_LEFT))
            }
            composeTestRule.waitForIdle()
            activity.onActivity(end)
            composeTestRule.waitForIdle()
        }

        gesture { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        waitFor("Ride first")
        assertFalse(isShown("Every ride"))

        gesture { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Every ride")
        assertFalse(isShown("Ride first"))
        activity.onActivity { assertFalse("It left the app", it.isFinishing) }
    }
}
