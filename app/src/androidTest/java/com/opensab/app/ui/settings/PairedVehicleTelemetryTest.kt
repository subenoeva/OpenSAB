package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.session.vehicle.KnownVehicle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairedVehicleTelemetryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val complete = PreviewMockData.sampleVehicle1.copy(firmwareVersion = FirmwareVersion("01", "07"))
    private val incomplete = PreviewMockData.sampleVehicle3.run {
        copy(firmwareVersion = null, vehicleInfo = vehicleInfo.copy(destinationId = DestinationId.UNKNOWN))
    }
    private var vehicles by mutableStateOf(listOf(complete, incomplete))
    private val edited = mutableListOf<KnownVehicle>()
    private val forgotten = mutableListOf<KnownVehicle>()

    private fun show() = composeTestRule.setContent {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            PairedVehiclesSection(vehicles, onEdit = { edited += it }, onDelete = { forgotten += it })
        }
    }

    private fun dataOf(vehicle: KnownVehicle) = composeTestRule
        .onNodeWithContentDescription(context.getString(R.string.cd_vehicle_telemetry, vehicle.displayName))

    private fun text(id: Int) = composeTestRule.onNodeWithText(context.getString(id))

    @Test
    fun nothingTechnicalShowsUntilItIsAskedFor() {
        show()

        composeTestRule.onNodeWithText("01.07").assertDoesNotExist()
        dataOf(complete).assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun eachMotorcycleOpensItsOwnData() {
        show()

        dataOf(complete).performClick()
        composeTestRule.onNodeWithText("01.07").assertExists()
        text(R.string.vehicle_profile_cluster_color).assertExists()
        text(R.string.vehicle_market_europe).assertExists()
        text(R.string.vehicle_profile_cluster_segment).assertDoesNotExist()

        dataOf(complete).performClick()
        dataOf(incomplete).performScrollTo().performClick()
        text(R.string.vehicle_profile_cluster_segment).assertExists()
        composeTestRule.onNodeWithText("01.07").assertDoesNotExist()
    }

    /** Connecting moves a motorcycle to the top of the list. */
    @Test
    fun whatIsOpenFollowsItsMotorcycle() {
        show()
        dataOf(complete).performClick()

        composeTestRule.runOnIdle { vehicles = listOf(incomplete, complete.copy(displayName = "Renamed")) }

        composeTestRule.onNodeWithText("01.07").assertExists()
        text(R.string.vehicle_profile_cluster_segment).assertDoesNotExist()
        dataOf(complete.copy(displayName = "Renamed")).performScrollTo().performClick()
        composeTestRule.onNodeWithText("01.07").assertDoesNotExist()
    }

    @Test
    fun editingAndForgettingStillNameTheirMotorcycle() {
        show()

        composeTestRule.onNodeWithText(incomplete.displayName).performScrollTo().performClick()
        composeTestRule
            .onAllNodesWithContentDescription(context.getString(R.string.cd_forget_motorcycle))[1]
            .performScrollTo().performClick()

        assertEquals(listOf(incomplete), edited)
        assertEquals(listOf(incomplete), forgotten)
    }
}
