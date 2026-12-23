package com.opensab.app.ui.safety

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What becomes of the app while a crash alert covers it. */
@RunWith(AndroidJUnit4::class)
class SosHostTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val up = AlertSnapshot(AlertRunId("run"), CrashAlertState.Countdown(15))
    private var alert by mutableStateOf(AlertSnapshot.NONE)
    private val cancelled = mutableListOf<AlertRunId>()

    private fun host(content: @Composable () -> Unit) = composeTestRule.setContent {
        SosHost(
            alert = alert,
            handlebarHeard = false,
            onCancel = { runId, _ -> cancelled += runId },
            onDismiss = {},
            content = content,
        )
    }

    private fun show(next: AlertSnapshot) {
        composeTestRule.runOnIdle { alert = next }
        composeTestRule.waitForIdle()
    }

    private val cancelLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.crash_alert_cancel_sos)

    @Test
    fun theScreenUnderneathIsOutOfReachAndComesBackAsItWas() {
        host {
            var count by remember { mutableIntStateOf(0) }
            Button(onClick = { count++ }, modifier = Modifier.fillMaxSize()) { Text("Tapped $count") }
        }
        composeTestRule.onNodeWithText("Tapped 0").performClick()

        show(up)
        composeTestRule.onNodeWithText("Tapped 1").assertDoesNotExist()
        composeTestRule.onRoot().performTouchInput { down(topCenter); up() }
        composeTestRule.onRoot().performTouchInput { down(centerLeft); up() }

        show(AlertSnapshot.NONE)
        composeTestRule.onNodeWithText("Tapped 1").assertExists()
        assertEquals(emptyList<AlertRunId>(), cancelled)
    }

    /** It lifts where the button that cancels has just appeared, over the one it came down on. */
    @Test
    fun aFingerAlreadyDownDoesNothingToEither() {
        var taps = 0
        host { Button(onClick = { taps++ }, modifier = Modifier.fillMaxSize()) { Text("Under") } }
        show(up)
        val cancel = composeTestRule.onNodeWithText(cancelLabel).fetchSemanticsNode().boundsInRoot.center
        show(AlertSnapshot.NONE)

        composeTestRule.onRoot().performTouchInput { down(cancel) }
        show(up)
        composeTestRule.onRoot().performTouchInput { up() }
        composeTestRule.waitForIdle()

        assertEquals(0, taps)
        assertEquals(emptyList<AlertRunId>(), cancelled)
    }

    /** What the loss of the motorcycle does: another screen arrives, with its own idea of Back. */
    @Test
    fun backReachesNothingNotEvenAScreenThatArrivesLater() {
        var backs = 0
        var later by mutableStateOf(false)
        host {
            BackHandler { backs++ }
            if (later) BackHandler { backs += 100 }
        }
        show(up)
        later = true
        composeTestRule.waitForIdle()

        Espresso.pressBack()
        composeTestRule.waitForIdle()

        assertEquals(0, backs)
        assertEquals(emptyList<AlertRunId>(), cancelled)
        composeTestRule.onNodeWithText(cancelLabel).assertExists()

        show(AlertSnapshot.NONE)
        Espresso.pressBack()
        composeTestRule.waitForIdle()
        assertEquals(100, backs)
    }

    @Test
    fun aDialogStepsAsideAndComesBackWithWhatWasTyped() {
        host {
            var text by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Edit") },
                text = { OutlinedTextField(text, { text = it }) },
                confirmButton = {},
            )
        }
        composeTestRule.onNode(hasSetTextAction()).performTextInput("Ana")

        show(up)
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
        composeTestRule.onNodeWithText(cancelLabel).performClick()
        assertEquals(listOf(up.runId), cancelled)

        show(AlertSnapshot.NONE)
        composeTestRule.onNodeWithText("Ana").assertExists()
    }

    @Test
    fun aDialogThatDeletesIsNotLeftWaiting() {
        host {
            var asking by remember { mutableStateOf(true) }
            Column { Text(if (asking) "Asking" else "Dropped") }
            if (asking) {
                AlertDialog(
                    onDismissRequest = { asking = false },
                    destructive = true,
                    title = { Text("Delete everything?") },
                    confirmButton = {},
                )
            }
        }
        show(up)
        show(AlertSnapshot.NONE)

        composeTestRule.onNodeWithText("Delete everything?").assertDoesNotExist()
        composeTestRule.onNodeWithText("Dropped").assertExists()
    }

    @Test
    fun theFieldBeingEditedLosesTheKeyboard() {
        host {
            var text by remember { mutableStateOf("") }
            OutlinedTextField(text, { text = it })
        }
        composeTestRule.onNode(hasSetTextAction()).performClick()
        show(up)
        assertEquals(0, composeTestRule.onAllNodesWithText("", substring = true).fetchSemanticsNodes().count { hasSetTextAction().matches(it) })

        show(AlertSnapshot.NONE)
        composeTestRule.onNode(hasSetTextAction() and SemanticsMatcher("any") { true }).assertIsNotFocused()
    }

    /** An export that ends under the alert would open another app over it. */
    @Test
    fun whatAScreenAsksForWaitsUntilTheAlertIsOver() {
        val events = Channel<String>(Channel.BUFFERED)
        val flow = events.receiveAsFlow()
        val seen = mutableListOf<String>()
        host { ObserveAsEvents(flow) { seen += it } }

        show(up)
        events.trySend("share")
        composeTestRule.waitForIdle()
        assertEquals(emptyList<String>(), seen)

        show(AlertSnapshot.NONE)
        assertEquals(listOf("share"), seen)
    }
}
