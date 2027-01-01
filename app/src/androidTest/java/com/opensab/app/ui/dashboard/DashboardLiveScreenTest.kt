package com.opensab.app.ui.dashboard

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.garage.GarageChoice
import com.opensab.app.ui.garage.GaragePanel
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.riding.RidingMenuUiIntent
import com.opensab.app.ui.riding.RidingMenuUiState
import com.opensab.app.ui.riding.ridingStageOf
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpFunction
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private val intents = mutableListOf<DashboardUiIntent>()
    private val vehicle = PreviewMockData.sampleVehicle1

    private val connected = DashboardUiState(
        sessionState = SabSessionState.Connected(vehicle, PreviewMockData.sampleSession1),
        sessionGeneration = 3,
        activeVehicle = vehicle,
        mirrorState = MirrorState.ClusterOwnsScreen(),
    )

    private var state by mutableStateOf(connected)

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun onText(id: Int, vararg args: Any) = composeTestRule.onNodeWithText(text(id, *args))
    private fun options() = composeTestRule.onNodeWithContentDescription(text(R.string.dashboard_options))
    private fun question() = onText(R.string.dashboard_disconnect_title, vehicle.displayName)

    // Coming to the foreground reads the permissions again, and nobody touched anything.
    private fun record(intent: DashboardUiIntent) {
        if (intent != DashboardUiIntent.RefreshPermissions) intents += intent
    }

    private val menuIntents = mutableListOf<RidingMenuUiIntent>()

    @Composable
    private fun Dashboard() = DashboardLiveScreen(
        state = state,
        menu = RidingMenuUiState(ridingStageOf(state.sessionState, state.mirrorState)),
        onIntent = ::record,
        onMenuIntent = { menuIntents += it },
        rideLine = { Text(RIDE_LINE) },
        rideChip = { Text(RIDE_CHIP) },
    )

    private fun show(initial: DashboardUiState = connected) {
        state = initial
        composeTestRule.setContent { Dashboard() }
    }

    private fun showAt(size: DpSize, initial: DashboardUiState, fontScale: Float = 1f, locale: String = "en") {
        state = initial
        composeTestRule.setContent {
            DeviceConfigurationOverride(
                // The bars of the device the test runs on are not those of the size it pretends to have.
                DeviceConfigurationOverride.WindowInsets(WindowInsetsCompat.CONSUMED) then
                    DeviceConfigurationOverride.ForcedSize(size) then
                    DeviceConfigurationOverride.FontScale(fontScale) then
                    DeviceConfigurationOverride.Locales(LocaleList(locale))
            ) {
                Dashboard()
            }
        }
    }

    private fun askToDisconnect() {
        options().performClick()
        onText(R.string.dashboard_disconnect_button).performClick()
        question().assertIsDisplayed()
    }

    private fun projecting(content: MirrorContent = MirrorContent.Lines) = MirrorState.Projecting(
        page = MirrorPage("MusicPage", "Music", emptyList(), ColorId.ORANGE, emptyList(), content),
        trail = listOf("RootMenu", "MusicPage"),
        delivery = MirrorDelivery.Rejected(status = 2, errorPosition = 7),
    )

    @Test
    fun disconnectingTakesTheOptionsTheButtonAndAnAnswer() {
        show()
        onText(R.string.dashboard_disconnect_button).assertDoesNotExist()

        askToDisconnect()
        assertEquals("Nothing is done before the answer", emptyList<DashboardUiIntent>(), intents)
        onText(R.string.dashboard_disconnect_confirm).performClick()

        assertEquals(listOf(DashboardUiIntent.Disconnect(sessionGeneration = 3)), intents)
        question().assertDoesNotExist()
    }

    @Test
    fun cancellingTheQuestionChangesNothing() {
        show()
        askToDisconnect()
        onText(R.string.dialog_action_cancel).performClick()

        question().assertDoesNotExist()
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun aDoubleTapOnTheAnswerDisconnectsOnce() {
        show()
        askToDisconnect()
        onText(R.string.dashboard_disconnect_confirm).performTouchInput {
            click()
            advanceEventTime(60)
            click()
        }

        assertEquals(1, intents.size)
    }

    /** The answer would otherwise land on a session nobody was asked about. */
    @Test
    fun theQuestionDoesNotOutliveItsSession() {
        show()
        askToDisconnect()
        composeTestRule.runOnIdle { state = connected.copy(sessionGeneration = 4) }

        question().assertDoesNotExist()
        onText(R.string.dashboard_disconnect_button).assertDoesNotExist()
    }

    @Test
    fun aCallClosesTheQuestionAndTakesTheOptionsAway() {
        show()
        askToDisconnect()
        composeTestRule.runOnIdle {
            state = connected.copy(mirrorState = projecting(MirrorContent.Call("Alice", "1", CallStatus.RINGING)))
        }

        question().assertDoesNotExist()
        options().assertDoesNotExist()
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
    }

    /** Nobody should find it waiting for a last tap once the alert is over. */
    @Test
    fun aCrashAlertClosesTheQuestionForGood() {
        var sosShown by mutableStateOf(false)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSosShown provides sosShown) {
                Dashboard()
            }
        }
        askToDisconnect()

        composeTestRule.runOnIdle { sosShown = true }
        question().assertDoesNotExist()
        composeTestRule.runOnIdle { sosShown = false }

        question().assertDoesNotExist()
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun aRotationClosesTheQuestion() {
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent { Dashboard() }
        askToDisconnect()

        restoration.emulateSavedInstanceStateRestore()

        question().assertDoesNotExist()
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun whatIsTouchedIsBigEnough() {
        show()
        options().assertHeightIsAtLeast(64.dp)
        onText(R.string.mirror_state_request_handover).assertHeightIsAtLeast(72.dp)
        options().performClick()
        onText(R.string.dashboard_disconnect_button).assertHeightIsAtLeast(64.dp).performClick()
        onText(R.string.dashboard_disconnect_confirm).assertHeightIsAtLeast(64.dp)
        onText(R.string.dialog_action_cancel).assertHeightIsAtLeast(64.dp)
    }

    @Test
    fun requestHandoverButtonEmitsRequestHandover() {
        show()
        onText(R.string.mirror_state_request_handover).performClick()
        assertEquals(listOf(DashboardUiIntent.RequestHandover(sessionGeneration = 3)), intents)
    }

    /** The last frame of a link that went. */
    @Test
    fun aLinkThatIsNotUpIsNotPresentedAsOne() {
        show(connected.copy(sessionState = SabSessionState.Connecting(ConnectionStep.ARMING_CHANNELS), mirrorState = projecting()))

        composeTestRule.onNodeWithText(vehicle.displayName).assertIsDisplayed()
        onText(R.string.dashboard_step_arming_channels).assertIsDisplayed()
        onText(R.string.riding_connecting_title).assertIsDisplayed()
        options().assertDoesNotExist()
        onText(R.string.mirror_state_request_handover).assertDoesNotExist()
    }

    /** Music, calls, messages and directions all need it, so it takes the only line there is. */
    @Test
    fun missingNotificationAccessGoesBeforeTheRideLog() {
        show()
        composeTestRule.onNodeWithText(RIDE_LINE).assertIsDisplayed()
        composeTestRule.runOnIdle { state = connected.copy(mediaAccessGranted = false) }
        composeTestRule.onNodeWithText(RIDE_LINE).assertDoesNotExist()

        onText(R.string.dashboard_notification_access_missing).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(DashboardUiIntent.OpenPermissions), intents)

        composeTestRule.runOnIdle { state = state.copy(mirrorState = projecting(MirrorContent.Call("Alice", "1", CallStatus.RINGING))) }
        onText(R.string.dashboard_notification_access_missing).assertDoesNotExist()
    }

    @Test
    fun callsThatCannotBeAnsweredAreToldBeforeOneComesIn() {
        show(connected.copy(answeringBlocked = true))

        onText(R.string.call_answer_blocked_title).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(DashboardUiIntent.OpenPermissions), intents)

        composeTestRule.runOnIdle { state = state.copy(mediaAccessGranted = false) }
        onText(R.string.call_answer_blocked_title).assertDoesNotExist()
        onText(R.string.dashboard_notification_access_missing).assertIsDisplayed()
    }

    /** The page of the dash is the screen, and what is not for every moment is behind one button. */
    @Test
    fun theOptionsTakeThePlaceOfThePageAndGiveItBack() {
        val music = projecting(MirrorContent.Music("Song", "Band", null, playing = true))
        show(connected.copy(mirrorState = music, garage = GaragePanel(null, listOf(GarageChoice("a", "Gate", null, chosen = false)), null)))
        composeTestRule.onNodeWithText("Song").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gate").assertDoesNotExist()

        options().performClick()
        composeTestRule.onNodeWithText("Song").assertDoesNotExist()
        composeTestRule.onNodeWithText(RIDE_CHIP).assertIsDisplayed()
        composeTestRule.onNodeWithText("Gate").assertIsDisplayed()

        Espresso.pressBack()
        composeTestRule.onNodeWithText("Song").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gate").assertDoesNotExist()
        assertEquals("the gesture was only for the options", emptyList<RidingMenuUiIntent>(), menuIntents)
    }

    /** It would be under the options, with nothing to say it is there. */
    @Test
    fun aNoticeOfTheDashClosesTheOptions() {
        show(connected.copy(mirrorState = projecting()))
        options().performClick()
        composeTestRule.runOnIdle {
            state = state.copy(mirrorState = projecting().copy(popUp = MirrorPopUp("p", "Come home", PopUpFunction.VOICE_INPUT, emptyList())))
        }
        composeTestRule.onNodeWithText("Come home").assertIsDisplayed()
    }

    @Test
    fun aStripDoesNotCloseTheOptions() {
        show(connected.copy(mirrorState = projecting()))
        options().performClick()
        onText(R.string.dashboard_disconnect_button).assertIsDisplayed()
        composeTestRule.runOnIdle {
            state = state.copy(mirrorState = projecting().copy(strip = MirrorStrip("42.3 km", PopUpFunction.RIDE_SUMMARY)))
        }
        onText(R.string.dashboard_disconnect_button).assertIsDisplayed()
    }

    @Test
    fun grantedNotificationAccessIsNotMentioned() {
        show(connected.copy(mediaAccessGranted = true))
        onText(R.string.dashboard_open_permissions).assertDoesNotExist()
    }

    @Test
    fun technicalDataOfTheMotorcycleIsNotOnTheDashboard() {
        show(connected.copy(activeVehicle = vehicle.copy(firmwareVersion = FirmwareVersion("01", "07"))))

        composeTestRule.onNodeWithText(vehicle.displayName).assertExists()
        composeTestRule.onNodeWithText("01.07").assertDoesNotExist()
    }

    /** The longest words at twice the size, on the narrowest phone. */
    @Test
    fun germanAtTwiceTheSizeIsNotCut() {
        val german = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        )
        showAt(DpSize(360.dp, 640.dp), connected, fontScale = 2f, locale = "de")

        composeTestRule.onNodeWithText(german.getString(R.string.mirror_state_request_handover), useUnmergedTree = true).assertIsWhole()
        composeTestRule.onNodeWithContentDescription(german.getString(R.string.dashboard_options)).performClick()
        composeTestRule.onNodeWithText(german.getString(R.string.dashboard_disconnect_button), useUnmergedTree = true).performScrollTo().assertIsWhole()
    }

    private fun SemanticsNodeInteraction.assertIsWhole() {
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        val text = layout.layoutInput.text.text
        // Not hasVisualOverflow: it is also true of a line narrower than the width it was offered.
        assertFalse("'$text' is cut in height", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertTrue(
                "'$text' is cut: line $line ends at ${layout.getLineRight(line)} of ${layout.size.width}",
                layout.getLineLeft(line) >= -1f && layout.getLineRight(line) <= layout.size.width + 1f
            )
            assertFalse("'$text' ends in dots", layout.isLineEllipsized(line))
        }
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue("'$text' breaks inside a word", text[end - 1].isWhitespace() || text[end - 1] == '-')
        }
    }

    private companion object {
        const val RIDE_LINE = "Recording"
        const val RIDE_CHIP = "The ride log"
    }
}
