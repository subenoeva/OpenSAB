package com.opensab.app.ui.scan

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VehicleScanScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun tappingScanButtonEmitsStartScan() {
        val intents = mutableListOf<VehicleScanUiIntent>()
        composeTestRule.setContent {
            VehicleScanScreen(
                state = VehicleScanUiState(blePermissionsGranted = true, isScanning = false),
                onIntent = { intents += it },
            )
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.scan_button_start))
            .performClick()

        assertEquals(VehicleScanUiIntent.StartScan, intents.last())
    }

    @Test
    fun missingBluetoothPermissionShowsBannerAndEmitsOpenPermissions() {
        val intents = mutableListOf<VehicleScanUiIntent>()
        composeTestRule.setContent {
            VehicleScanScreen(
                state = VehicleScanUiState(blePermissionsGranted = false),
                onIntent = { intents += it },
            )
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.permission_grant_button))
            .performClick()

        assertEquals(VehicleScanUiIntent.OpenPermissions, intents.last())
    }

    @Test
    fun aClusterToResetOffersTheBluetoothSettings() {
        composeTestRule.setContent {
            VehicleScanScreen(state = VehicleScanUiState(error = ScanError.ClusterResetRequired), onIntent = {})
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.connection_problem_open_bluetooth))
            .assertIsDisplayed()
    }

    @Test
    fun anyOtherErrorDoesNotOfferThem() {
        composeTestRule.setContent {
            VehicleScanScreen(state = VehicleScanUiState(error = ScanError.TransportUnreachable), onIntent = {})
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.connection_problem_open_bluetooth))
            .assertDoesNotExist()
    }
}
