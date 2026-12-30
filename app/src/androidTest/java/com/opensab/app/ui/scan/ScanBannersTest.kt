package com.opensab.app.ui.scan

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.common.ConnectionProblem
import com.opensab.app.ui.common.ConnectionProblemAction
import com.opensab.app.ui.common.ConnectionProblemIntent
import com.opensab.sab.session.SessionAttemptId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanBannersTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val problem = ConnectionProblem(
        vehicleName = "Forza",
        error = ScanError.TransportUnreachable,
        action = ConnectionProblemAction.Retry,
        attempt = SessionAttemptId("failed"),
    )

    @Test
    fun theProblemGoesAboveTheOtherTwo() {
        show(problem)

        val title = context.getString(R.string.connection_problem_title, "Forza")
        val top = composeTestRule.onNodeWithText(title).getUnclippedBoundsInRoot().top
        assertTrue(top < composeTestRule.onNodeWithText("setup").getUnclippedBoundsInRoot().top)
        assertTrue(top < composeTestRule.onNodeWithText("update").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun tryingAgainNamesTheAttemptThatFailed() {
        val intents = show(problem)

        composeTestRule.onNodeWithText(context.getString(R.string.connection_problem_retry)).performClick()

        assertEquals(listOf(ConnectionProblemIntent.RetryConnection(problem.attempt)), intents)
    }

    @Test
    fun aMissingKeyOpensTheBluetoothSettings() {
        val intents = show(
            problem.copy(error = ScanError.ClusterResetRequired, action = ConnectionProblemAction.OpenBluetoothSettings)
        )

        composeTestRule.onNodeWithText(context.getString(R.string.connection_problem_open_bluetooth)).performClick()

        assertEquals(listOf(ConnectionProblemIntent.OpenBluetoothSettings), intents)
    }

    private fun show(problem: ConnectionProblem): List<ConnectionProblemIntent> {
        val intents = mutableListOf<ConnectionProblemIntent>()
        composeTestRule.setContent {
            Column {
                ScanBanners(
                    problem = problem,
                    onProblemIntent = { intents += it },
                    setup = { Text("setup") },
                    update = { Text("update") },
                )
            }
        }
        return intents
    }
}
