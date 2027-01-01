package com.opensab.app.ui.rides

import android.content.Context
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RideMinimumDistanceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val off = context.getString(R.string.settings_rides_minimum_off)
    private val intents = mutableListOf<RideSettingsUiIntent>()

    private fun orMore(distance: String) = context.getString(R.string.settings_rides_minimum_value, distance)

    private fun show(settings: RideSettings) = composeTestRule.setContent {
        RideSettingsScreen(RideSettingsUiState(settings = settings), onIntent = { intents += it })
    }

    private fun choice(text: String): SemanticsNodeInteraction {
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        return composeTestRule.onNodeWithText(text)
    }

    @Test
    fun theChoicesFollowTheUnitOfTheLog() {
        show(RideSettings())

        choice(off).assertIsDisplayed().assertIsEnabled().assertIsSelected()
        for (distance in listOf("5 km", "10 km", "20 km")) choice(orMore(distance)).assertIsDisplayed().assertIsNotSelected()
    }

    @Test
    fun theChoicesAreRoundInMilesToo() {
        show(RideSettings(distanceUnit = RideDistanceUnit.MILES))

        for (distance in listOf("3 mi", "6 mi", "12 mi")) choice(orMore(distance)).assertIsDisplayed()
    }

    @Test
    fun pickingOneSavesIt() {
        show(RideSettings())

        choice(orMore("10 km")).performClick()

        val update = intents.single() as RideSettingsUiIntent.Update
        assertEquals(RideSettings(minimumDistance = RideMinimumDistance.MEDIUM), update.transform(RideSettings()))
    }

    @Test
    fun withTheLogOffNothingCanBePicked() {
        show(RideSettings(enabled = false))

        for (text in listOf(off, orMore("5 km"), orMore("10 km"), orMore("20 km"))) choice(text).assertIsNotEnabled()
    }
}
