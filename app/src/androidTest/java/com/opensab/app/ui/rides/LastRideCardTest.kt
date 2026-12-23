package com.opensab.app.ui.rides

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LastRideCardTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val title = ApplicationProvider.getApplicationContext<Context>().getString(R.string.last_ride_title)
    private val newer = RidesPreviewData.ride("b", daysAgo = 0, km = 84.2, title = "Over the pass")
    private val older = RidesPreviewData.ride("a", daysAgo = 400, km = 12.3, title = null)

    private fun last(vararg rides: RideDocument) =
        LastRidePresentation.of(rides.toList(), RideDistanceUnit.MILES)

    @Test
    fun itTellsTheRideInTheUnitsOfTheLogAndOpensIt() {
        val opened = mutableListOf<String>()
        composeTestRule.setContent { LastRideCard(last(newer, older)!!, opened::add, zone = ZoneOffset.UTC) }

        val distance = RideFormat.distance(newer.summary!!.distanceMeters, RideDistanceUnit.MILES, Locale.getDefault())
        composeTestRule.onNode(hasText(distance, substring = true)).assertIsDisplayed()
        composeTestRule.onNodeWithText("Over the pass").performClick()
        assertEquals(listOf("b"), opened)
    }

    /** Deleted one by one: the one before, told by its date with the year, and then nothing at all. */
    @Test
    fun aDeletedRideGoesAndTheLastOneLeavesNoGap() {
        var ride by mutableStateOf(last(newer, older))
        composeTestRule.setContent {
            Column(Modifier.testTag("around")) { ride?.let { LastRideCard(it, onOpen = {}, zone = ZoneOffset.UTC) } }
        }

        ride = last(older)
        composeTestRule.onNodeWithText("Over the pass").assertDoesNotExist()
        composeTestRule.onNodeWithText(RideFormat.dateTime(older.summary!!.startMillis, ZoneOffset.UTC, Locale.getDefault())).assertIsDisplayed()

        ride = last()
        composeTestRule.onNodeWithText(title).assertDoesNotExist()
        assertEquals(0, composeTestRule.onNodeWithTag("around").fetchSemanticsNode().size.height)
    }
}
