package com.opensab.app.ui.settings

import android.content.Context
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ForgetVehicleDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val vehicle = PreviewMockData.sampleVehicle1
    private val intents = mutableListOf<SettingsUiIntent>()

    private fun show() = composeTestRule.setContent {
        ForgetVehicleDialog(vehicle = vehicle, onIntent = { intents += it }, onDismiss = {})
    }

    private fun text(id: Int) =
        composeTestRule.onNodeWithText(ApplicationProvider.getApplicationContext<Context>().getString(id))

    @Test
    fun theKeyIsKeptUnlessAskedOtherwise() {
        show()

        text(R.string.dialog_forget_vehicle_erase_key).assertIsOff()
        text(R.string.dialog_action_forget).performClick()

        assertEquals(listOf(SettingsUiIntent.ForgetVehicle(vehicle.macAddress, eraseKey = false)), intents)
    }

    @Test
    fun tickingTheBoxErasesTheKey() {
        show()

        text(R.string.dialog_forget_vehicle_erase_key).performClick()
        text(R.string.dialog_forget_vehicle_erase_key).assertIsOn()
        text(R.string.dialog_action_forget).performClick()

        assertEquals(listOf(SettingsUiIntent.ForgetVehicle(vehicle.macAddress, eraseKey = true)), intents)
    }
}
