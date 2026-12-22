package com.opensab.app.ui.dashboard

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DashboardLiveScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun disconnectButtonIsClickableAndEmitsDisconnect() {
        val intents = mutableListOf<DashboardUiIntent>()
        composeTestRule.setContent {
            DashboardLiveScreen(
                state = DashboardUiState(
                    mirrorState = MirrorState.ClusterOwnsScreen(
                        handoverPending = false,
                        grantOverdue = false,
                    ),
                    mediaAccessGranted = false,
                ),
                onIntent = { intents += it },
            )
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.dashboard_disconnect_button))
            .performClick()

        assertEquals(DashboardUiIntent.Disconnect, intents.last())
    }

    @Test
    fun requestHandoverButtonEmitsRequestHandover() {
        val intents = mutableListOf<DashboardUiIntent>()
        composeTestRule.setContent {
            DashboardLiveScreen(
                state = DashboardUiState(
                    mirrorState = MirrorState.ClusterOwnsScreen(
                        handoverPending = false,
                        grantOverdue = false,
                    ),
                ),
                onIntent = { intents += it },
            )
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.mirror_state_request_handover))
            .performClick()

        assertEquals(DashboardUiIntent.RequestHandover, intents.last())
    }

    /** Music, calls, messages and directions all need it, so it cannot sit inside the music card. */
    @Test
    fun missingNotificationAccessIsExplainedAboveWhatNeedsIt() {
        val intents = mutableListOf<DashboardUiIntent>()
        composeTestRule.setContent {
            DashboardLiveScreen(state = DashboardUiState(mediaAccessGranted = false), onIntent = { intents += it })
        }

        val notice = composeTestRule
            .onNodeWithText(context.getString(R.string.permission_notification_access_desc))
            .fetchSemanticsNode().boundsInRoot
        val riding = composeTestRule
            .onNodeWithText(context.getString(R.string.riding_open))
            .fetchSemanticsNode().boundsInRoot
        assertTrue("$notice is not above $riding", notice.bottom <= riding.top)

        composeTestRule.onNodeWithText(context.getString(R.string.dashboard_open_permissions)).performClick()
        assertEquals(DashboardUiIntent.OpenPermissions, intents.last())
    }

    @Test
    fun grantedNotificationAccessIsNotMentioned() {
        composeTestRule.setContent {
            DashboardLiveScreen(state = DashboardUiState(mediaAccessGranted = true), onIntent = {})
        }

        composeTestRule.onNodeWithText(context.getString(R.string.dashboard_open_permissions)).assertDoesNotExist()
    }

    @Test
    fun technicalDataOfTheMotorcycleIsNotOnTheDashboard() {
        val vehicle = PreviewMockData.sampleVehicle1.copy(firmwareVersion = FirmwareVersion("01", "07"))
        composeTestRule.setContent {
            DashboardLiveScreen(state = DashboardUiState(activeVehicle = vehicle), onIntent = {})
        }

        composeTestRule.onNodeWithText(vehicle.displayName).assertExists()
        composeTestRule.onNodeWithText("01.07").assertDoesNotExist()
    }

    @Test
    fun ridingModeIsOfferedOnlyWhereItIsToBeTried() {
        var offered by mutableStateOf(false)
        val intents = mutableListOf<DashboardUiIntent>()
        composeTestRule.setContent {
            DashboardLiveScreen(state = DashboardUiState(), onIntent = { intents += it }, offersRidingMode = offered)
        }
        val button = composeTestRule.onNodeWithText(context.getString(R.string.riding_open))
        button.assertDoesNotExist()

        offered = true
        button.performClick()

        assertEquals(DashboardUiIntent.OpenRidingMode, intents.last())
    }
}
