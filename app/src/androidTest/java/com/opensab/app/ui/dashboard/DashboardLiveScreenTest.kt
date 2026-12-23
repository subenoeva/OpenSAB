package com.opensab.app.ui.dashboard

import android.content.Context
import android.content.res.Configuration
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
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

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

    private fun show(initial: DashboardUiState = connected) {
        state = initial
        composeTestRule.setContent { DashboardLiveScreen(state = state, onIntent = ::record) }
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
                DashboardLiveScreen(state = state, onIntent = ::record)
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
        composeTestRule.onNodeWithText("Alice").assertDoesNotExist()
    }

    /** Nobody should find it waiting for a last tap once the alert is over. */
    @Test
    fun aCrashAlertClosesTheQuestionForGood() {
        var sosShown by mutableStateOf(false)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalSosShown provides sosShown) {
                DashboardLiveScreen(state = state, onIntent = ::record)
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
        restoration.setContent { DashboardLiveScreen(state = state, onIntent = ::record) }
        askToDisconnect()

        restoration.emulateSavedInstanceStateRestore()

        question().assertDoesNotExist()
        assertEquals(emptyList<DashboardUiIntent>(), intents)
    }

    @Test
    fun whatIsTouchedIsBigEnough() {
        show()
        options().assertHeightIsAtLeast(64.dp)
        onText(R.string.riding_open).assertHeightIsAtLeast(72.dp)
        options().performClick()
        onText(R.string.dashboard_disconnect_button).assertHeightIsAtLeast(64.dp).performClick()
        onText(R.string.dashboard_disconnect_confirm).assertHeightIsAtLeast(64.dp)
        onText(R.string.dialog_action_cancel).assertHeightIsAtLeast(64.dp)
    }

    @Test
    fun theDeliveryOpensOnATouchAndANewSessionFoldsIt() {
        show(connected.copy(mirrorState = projecting()))
        val short = onText(R.string.dashboard_delivery_rejected)
        val whole = onText(R.string.mirror_delivery_rejected)
        whole.assertDoesNotExist()

        short.assertHeightIsAtLeast(64.dp).performClick()
        whole.assertIsDisplayed()
        val way = listOf(R.string.mirror_action_open_root_menu, R.string.cluster_header_music)
        composeTestRule.onNodeWithText(way.joinToString(text(R.string.mirror_state_trail_separator)) { text(it) })
            .assertIsDisplayed()

        composeTestRule.runOnIdle { state = state.copy(sessionGeneration = 4) }
        whole.assertDoesNotExist()
    }

    @Test
    fun requestHandoverButtonEmitsRequestHandover() {
        show()
        onText(R.string.mirror_state_request_handover).performClick()
        assertEquals(listOf(DashboardUiIntent.RequestHandover), intents)
    }

    @Test
    fun aRequestAlreadyMadeCannotBeRepeated() {
        show(connected.copy(mirrorState = MirrorState.ClusterOwnsScreen(handoverPending = true)))
        onText(R.string.mirror_state_handover_pending).assertIsNotEnabled()
    }

    /** The last motorcycle stays in sight, but it must not pass for one that is connected. */
    @Test
    fun aLinkThatIsNotUpIsNotPresentedAsOne() {
        show(connected.copy(sessionState = SabSessionState.Connecting(ConnectionStep.ARMING_CHANNELS)))

        onText(R.string.dashboard_previous_vehicle).assertIsDisplayed()
        composeTestRule.onNodeWithText(vehicle.displayName).assertIsDisplayed()
        onText(R.string.dashboard_step_arming_channels).assertIsDisplayed()
        options().assertDoesNotExist()
        onText(R.string.mirror_state_request_handover).assertDoesNotExist()
        onText(R.string.riding_open).assertIsNotEnabled()
    }

    /** Music, calls, messages and directions all need it, so it goes before all of them. */
    @Test
    fun missingNotificationAccessIsExplainedAboveWhatNeedsIt() {
        show(connected.copy(mediaAccessGranted = false))

        val notice = onText(R.string.permission_notification_access_desc).fetchSemanticsNode().boundsInRoot
        val riding = onText(R.string.riding_open).fetchSemanticsNode().boundsInRoot
        assertTrue("$notice is not above $riding", notice.bottom <= riding.top)

        onText(R.string.dashboard_open_permissions).performScrollTo().performClick()
        assertEquals(listOf(DashboardUiIntent.OpenPermissions), intents)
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

    /** Lying down there is little height, and the missing access used to push the way in out of it. */
    @Test
    fun inLandscapeTheWayInIsWholeNextToTheNotice() {
        val size = DpSize(812.dp, 375.dp)
        showAt(size, connected.copy(mediaAccessGranted = false))

        val notice = onText(R.string.permission_notification_access_desc).getUnclippedBoundsInRoot()
        val riding = onText(R.string.riding_open).getUnclippedBoundsInRoot()
        assertTrue("$riding does not fit in $size", riding.bottom <= size.height)
        assertTrue("$notice is not beside $riding", notice.right <= riding.left)
        options().assertIsDisplayed()
    }

    @Test
    fun ridingModeIsOfferedOnlyWhereItIsSwitchedOn() {
        var offered by mutableStateOf(false)
        composeTestRule.setContent {
            DashboardLiveScreen(state = connected, onIntent = ::record, offersRidingMode = offered)
        }
        onText(R.string.riding_open).assertDoesNotExist()

        composeTestRule.runOnIdle { offered = true }
        onText(R.string.riding_open).performClick()

        assertEquals(listOf(DashboardUiIntent.OpenRidingMode), intents)
    }

    /** The longest words at twice the size, on the narrowest phone. */
    @Test
    fun germanAtTwiceTheSizeIsNotCut() {
        val german = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        )
        showAt(DpSize(360.dp, 640.dp), connected, fontScale = 2f, locale = "de")

        composeTestRule.onNodeWithContentDescription(german.getString(R.string.dashboard_options)).performClick()
        for (id in listOf(R.string.dashboard_disconnect_button, R.string.mirror_state_request_handover, R.string.riding_open)) {
            composeTestRule.onNodeWithText(german.getString(id), useUnmergedTree = true).performScrollTo().assertIsWhole()
        }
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
}
