package com.opensab.app.debug.scenario

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.debug.DebugGalleryActivity
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.scan.VehicleScanUiEvent
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Goes in through [DebugGalleryActivity], the same door the shell uses. */
@RunWith(AndroidJUnit4::class)
class UiScenarioHostTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun open(scenario: UiScenario, block: (ActivityScenario<DebugGalleryActivity>) -> Unit) {
        val intent = Intent(context, DebugGalleryActivity::class.java)
            .putExtra(DebugGalleryActivity.EXTRA_SCREEN, scenario.id)
        ActivityScenario.launch<DebugGalleryActivity>(intent).use(block)
    }

    @Test
    fun withoutPermissionOnlyGrantingIsPossible() = open(UiScenario.SCAN_NO_PERMISSION) { activity ->
        composeTestRule.onNodeWithText(text(R.string.scan_button_start)).assertIsNotEnabled()

        composeTestRule.onNodeWithText(text(R.string.permission_grant_button)).performClick()

        val asked = lastEventDescription(VehicleScanUiEvent.NavigateToPermissions.toString())
        composeTestRule.onNodeWithContentDescription(asked).assertExists()

        activity.recreate()

        composeTestRule.onNodeWithContentDescription(asked).assertExists()
        composeTestRule.onNodeWithText(text(R.string.scan_button_start)).assertIsNotEnabled()
        composeTestRule.onNodeWithText(text(R.string.permission_grant_button)).assertIsEnabled()
    }

    @Test
    fun aRunningScanAndItsDeviceSurviveRecreation() = open(UiScenario.SCAN_TEST_DEVICE) { activity ->
        composeTestRule.onNodeWithText(text(R.string.scan_button_start)).performClick()
        composeTestRule.onNodeWithText(text(R.string.scan_button_stop)).assertIsDisplayed()

        activity.recreate()

        composeTestRule.onNodeWithText(text(R.string.scan_nearby_devices, 1)).assertExists()
        composeTestRule.onNodeWithText(text(R.string.scan_button_stop)).performClick()
        composeTestRule.onNodeWithText(text(R.string.scan_button_start)).assertIsEnabled()
    }

    @Test
    fun aPairingHeldAcrossRecreationCanBeCancelled() = open(UiScenario.SCAN_TEST_DEVICE) { activity ->
        composeTestRule.onNodeWithText(PreviewMockData.sampleScannedDevices.first().name).performClick()
        composeTestRule.onNodeWithText(text(R.string.pairing_cluster_color)).performClick()
        composeTestRule.onNodeWithText(text(R.string.device_pairing_progress)).assertExists()

        activity.recreate()

        composeTestRule.onNodeWithText(text(R.string.device_pairing_progress)).assertExists()
        composeTestRule.onNodeWithContentDescription(text(R.string.cd_cancel_pairing)).performClick()
        composeTestRule.onNodeWithText(text(R.string.device_pairing_progress)).assertDoesNotExist()
    }

    @Test
    fun aMotorcycleThatConnectedIsNotAskedAboutAgain() {
        val name = PreviewMockData.sampleScannedDevices.first().name
        val session = UiScenarioSession(Dispatchers.Main.immediate)
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity {
                it.setContent { UiScenarioHost(UiScenario.SCAN_TEST_DEVICE, session) }
            }
            composeTestRule.onNodeWithText(name).performClick()
            composeTestRule.onNodeWithText(text(R.string.pairing_cluster_segment)).performClick()
            while (session.state.value !is SabSessionState.Connected) {
                composeTestRule.runOnIdle { session.advance() }
                composeTestRule.waitForIdle()
            }
            composeTestRule.onNodeWithText(text(R.string.scan_saved_motorcycles, 1)).assertIsDisplayed()

            session.stop(SessionOrigin.DASHBOARD)
            composeTestRule.waitUntil { session.state.value is SabSessionState.Disconnected }
            composeTestRule.onNodeWithText(name).performClick()

            composeTestRule.onNodeWithText(text(R.string.pairing_cluster_question_title)).assertDoesNotExist()
            composeTestRule.onAllNodesWithText(text(R.string.device_pairing_progress)).onFirst().assertExists()
        }
    }

    /** The way there and back, with the motorcycle's part sent in the way the shell sends it. */
    @Test
    fun theJourneyGoesFromAnEmptyScanToTheDashboardAndBack() {
        val name = PreviewMockData.sampleScannedDevices.first().name
        val intent = Intent(context, DebugGalleryActivity::class.java)
            .putExtra(DebugGalleryActivity.EXTRA_SCREEN, DebugGalleryActivity.SCREEN_MOTO_JOURNEY)
        ActivityScenario.launch<DebugGalleryActivity>(intent).use { activity ->
            fun perform(step: MotoJourney.Step) {
                activity.onActivity {
                    it.startActivity(
                        Intent(it, DebugGalleryActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra(DebugGalleryActivity.EXTRA_STEP, step.name)
                    )
                }
            }
            fun waitFor(text: String) = composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }

            perform(MotoJourney.Step.FIND)
            waitFor(name)
            composeTestRule.onNodeWithText(name).performClick()
            composeTestRule.onNodeWithText(text(R.string.pairing_cluster_color)).performClick()
            perform(MotoJourney.Step.CONNECT)
            waitFor(text(R.string.mirror_state_request_handover))

            activity.recreate()
            composeTestRule.onNodeWithText(text(R.string.dashboard_open_permissions)).assertExists()
            composeTestRule.onNodeWithText(text(R.string.mirror_state_request_handover)).performClick()
            waitFor(text(R.string.mirror_state_handover_pending))
            perform(MotoJourney.Step.CONFIRM)
            waitFor(text(R.string.dashboard_delivery_confirmed))

            composeTestRule.onNodeWithContentDescription(text(R.string.dashboard_options)).performClick()
            composeTestRule.onNodeWithText(text(R.string.dashboard_disconnect_button)).performClick()
            composeTestRule.onNodeWithText(text(R.string.dashboard_disconnect_confirm)).performClick()
            waitFor(text(R.string.scan_button_start))
        }
    }
}
