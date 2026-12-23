package com.opensab.app.ui.safety

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensab.app.MainActivity
import com.opensab.app.R
import com.opensab.app.di.ReceiverEntryPoint
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import dagger.hilt.android.EntryPointAccessors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Both windows of the app over its own controller, and only with a test alert: it never sends an SMS. */
@RunWith(AndroidJUnit4::class)
class CrashAlertActivityTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val controller: CrashAlertController by lazy {
        EntryPointAccessors.fromApplication(context, ReceiverEntryPoint::class.java).crashAlertController()
    }

    /** With notifications blocked the app opens the alert screen by itself, over the window under test. */
    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun endTheAlert() {
        controller.alert.value.runId?.let {
            controller.cancelIfCurrent(it, simulationOnly = true)
            controller.dismissIfCurrent(it)
        }
    }

    /** The one it had before the window opened may take a moment to go. */
    private fun noNoticeIsDrawnOverIt() = composeTestRule.waitUntil(10_000) {
        context.getSystemService(NotificationManager::class.java).activeNotifications.none { it.notification.category == Notification.CATEGORY_ALARM }
    }

    private fun <A : Activity> aRotationKeepsTheAlertAndItsButtonEndsIt(window: Class<A>) {
        controller.startCountdown(isSimulation = true)
        val run = controller.alert.value.runId
        val cancel = context.getString(R.string.crash_alert_cancel_test)
        ActivityScenario.launch<A>(Intent(context, window)).use { scenario ->
            composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText(cancel).fetchSemanticsNodes().isNotEmpty() }
            noNoticeIsDrawnOverIt()
            val before = (controller.state.value as CrashAlertState.Countdown).secondsRemaining

            scenario.recreate()

            composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText(cancel).fetchSemanticsNodes().isNotEmpty() }
            noNoticeIsDrawnOverIt()
            assertEquals("The same alert", run, controller.alert.value.runId)
            assertTrue((controller.state.value as CrashAlertState.Countdown).secondsRemaining <= before)

            composeTestRule.onNodeWithText(cancel).performClick()

            assertEquals(CrashAlertState.Idle, controller.state.value)
            if (window == CrashAlertActivity::class.java) {
                // It leaves the screen at once. Android then gives a busy launcher ten seconds to settle first.
                composeTestRule.waitUntil(20_000) { scenario.state == Lifecycle.State.DESTROYED }
            } else {
                composeTestRule.waitUntil(5_000) { composeTestRule.onAllNodes(hasText(cancel)).fetchSemanticsNodes().isEmpty() }
            }
        }
    }

    @Test
    fun theWindowOverTheLockScreen() = aRotationKeepsTheAlertAndItsButtonEndsIt(CrashAlertActivity::class.java)

    @Test
    fun theAppItself() = aRotationKeepsTheAlertAndItsButtonEndsIt(MainActivity::class.java)
}
