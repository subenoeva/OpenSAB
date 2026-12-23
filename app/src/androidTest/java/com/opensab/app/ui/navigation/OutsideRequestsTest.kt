package com.opensab.app.ui.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OutsideRequestsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** The sheet is drawn over the tabs, so what is asked for later would open under it. */
    @Test
    fun aScreenAskedForLaterIsNotLeftUnderTheUpdateSheet() {
        val inbox = OutsideInbox()
        val sheet = mutableStateOf(false)
        composeTestRule.setContent {
            val navigator = rememberAppNavigator(AppRoute.Scan, mutableStateOf(false), exit = {})
            OutsideRequests(navigator, inbox, showUpdate = { sheet.value = true }, hideUpdate = { sheet.value = false }) {}
        }

        for (screen in listOf(OutsideRequest.Ride("a"), OutsideRequest.Maintenance)) {
            composeTestRule.runOnIdle { inbox.ask(OutsideRequest.Update) }
            composeTestRule.runOnIdle { assertEquals(true, sheet.value) }
            composeTestRule.runOnIdle { inbox.ask(screen) }
            composeTestRule.runOnIdle { assertEquals("$screen", false, sheet.value) }
        }
    }
}
