package com.opensab.app.ui.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnceOutOfSetupTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val restoration by lazy { StateRestorationTester(composeTestRule) }
    private val connected = mutableStateOf(false)
    private lateinit var navigator: AppNavigator
    private var runs = 0

    private fun open(start: AppRoute) = restoration.setContent {
        navigator = rememberAppNavigator(start, connected, exit = {})
        OnceOutOfSetup(navigator) { runs++ }
    }

    private fun assertRuns(expected: Int) = composeTestRule.runOnIdle { assertEquals(expected, runs) }

    @Test
    fun itWaitsForTheAssistantToCloseAlsoAcrossARotation() {
        open(AppRoute.Setup)
        composeTestRule.runOnIdle { navigator.dispatch(TabAction.Push(AppRoute.Permissions)) }
        assertRuns(0)
        restoration.emulateSavedInstanceStateRestore()
        assertRuns(0)

        composeTestRule.runOnIdle {
            navigator.dispatch(TabAction.Close(AppRoute.Permissions))
            navigator.dispatch(TabAction.Close(AppRoute.Setup))
        }
        assertRuns(1)
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.runOnIdle { navigator.openSetup() }
        composeTestRule.runOnIdle { navigator.dispatch(TabAction.Close(AppRoute.Setup)) }
        assertRuns(1)
    }

    @Test
    fun aMotorcycleThatPutsItAsideCountsAsClosed() {
        open(AppRoute.Setup)
        composeTestRule.runOnIdle { connected.value = true }
        assertRuns(1)
    }

    @Test
    fun withoutTheAssistantItRunsAtOnce() {
        open(AppRoute.Scan)
        assertRuns(1)
    }
}
