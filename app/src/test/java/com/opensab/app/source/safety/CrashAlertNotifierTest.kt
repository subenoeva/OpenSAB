package com.opensab.app.source.safety

import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Wherever the motorcycle is, the phone always offers a way to stop the SOS. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertNotifierTest {

    private val alert = MutableStateFlow(AlertSnapshot.NONE)
    private var run = AlertRunId("first")

    /** Moves the alert of the current [run]. */
    private val state = object {
        var value: CrashAlertState
            get() = alert.value.state
            set(next) {
                alert.value = if (next is CrashAlertState.Idle) AlertSnapshot.NONE else AlertSnapshot(run, next)
            }
    }
    private val poster = RecordingPoster()

    private class RecordingPoster : CrashAlertNotifier.Poster {
        var allowed = true
        var failures = 0
        var alert: CrashAlertState? = CrashAlertState.Countdown(3)
        val results = mutableListOf<CrashAlertState>()
        var screensOpened = 0
        override fun createChannel() = Unit
        override fun canPost() = allowed
        val calls = mutableListOf<String>()
        override fun showAlert(alert: AlertSnapshot, again: Boolean) {
            if (failures > 0) {
                failures--
                error("The system refused the notification")
            }
            calls += "show ${alert.runId?.value}" + if (again) " again" else ""
            this.alert = alert.state
        }

        override fun clearAlert() {
            calls += "clear"
            alert = null
        }

        val quietResults = mutableListOf<CrashAlertState>()
        override fun showResult(state: CrashAlertState, quietly: Boolean) {
            if (quietly) quietResults += state else results += state
        }

        override fun openAlertScreen() {
            screensOpened++
        }
    }

    private fun TestScope.start() {
        screens = CrashAlertScreens(backgroundScope)
        CrashAlertNotifier(alert, screens.inFront, poster, backgroundScope).start()
        poster.calls.clear()
    }

    private lateinit var screens: CrashAlertScreens
    private val app = "The app"

    @Test
    fun withTheAlertInFrontNothingIsDrawnOverIt() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, null)
        state.value = CrashAlertState.Countdown(30)
        assertEquals("A moment for the screen to draw it", emptyList<String>(), poster.calls)

        screens.show(app, run)
        state.value = CrashAlertState.Countdown(29)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        assertEquals(emptyList<String>(), poster.calls)
    }

    @Test
    fun aScreenInFrontThatDoesNotDrawTheAlertDoesNotHideIt() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, null)
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(listOf("show first"), poster.calls)
    }

    @Test
    fun aScreenThatDrawsAnotherAlertDoesNotHideThisOne() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, AlertRunId("another"))
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(listOf("show first"), poster.calls)
    }

    @Test
    fun leavingTheScreenBringsItUpAtOnceWithItsSound() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, null)
        state.value = CrashAlertState.Countdown(30)
        screens.show(app, run)
        screens.leave(app)
        assertEquals("Without waiting for the next second", listOf("show first"), poster.calls)
    }

    @Test
    fun leavingBeforeTheScreenHasDrawnItBringsItUpAtOnce() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, null)
        state.value = CrashAlertState.Countdown(30)
        screens.leave(app)
        assertEquals(listOf("show first"), poster.calls)
    }

    @Test
    fun itSoundsOnceHoweverOftenTheScreenComesAndGoes() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(30)
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(29)
        screens.leave(app)
        state.value = CrashAlertState.Countdown(28)
        screens.show(app, run)
        screens.leave(app)

        assertEquals(
            listOf("show first", "clear", "show first again", "show first again", "clear", "show first again"),
            poster.calls,
        )
    }

    @Test
    fun aRotationWithTimeToSpareBringsNothingUp() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(6)
        screens.turn(app)
        screens.show("After the turn", run)
        assertEquals(emptyList<String>(), poster.calls)
    }

    @Test
    fun aRotationNeverHidesTheLastSecondsToCancel() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(5)
        screens.turn(app)
        assertEquals("At once", listOf("show first"), poster.calls)
    }

    @Test
    fun theLastSecondsEndTheWaitOfARotation() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(6)
        screens.turn(app)
        assertEquals(emptyList<String>(), poster.calls)
        state.value = CrashAlertState.Countdown(5)
        assertEquals(listOf("show first"), poster.calls)
    }

    @Test
    fun aRotationNeverHidesARetryThatCanBeCancelled() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, run)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        screens.turn(app)
        assertEquals(listOf("show first"), poster.calls)
    }

    @Test
    fun withoutNotificationsLeavingDuringARetryOpensTheScreen() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(1)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        assertEquals(0, poster.screensOpened)
        screens.leave(app)
        assertEquals(1, poster.screensOpened)
    }

    /** Android may refuse to open it, and does not say so. */
    @Test
    fun withoutNotificationsAnAlertNobodySeesTriesTheScreenOnceMoreInTheRetries() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        state.value = CrashAlertState.Countdown(2)
        state.value = CrashAlertState.Countdown(1)
        state.value = CrashAlertState.SosSending
        assertEquals(1, poster.screensOpened)

        state.value = CrashAlertState.SosRetryPending
        assertEquals(2, poster.screensOpened)

        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        screens.show(app, run)
        screens.turn(app)
        screens.show("After the turn", run)
        screens.leave("After the turn")
        assertEquals("Not again for another refusal, a turn or a window that leaves", 2, poster.screensOpened)
    }

    @Test
    fun withoutNotificationsLosingInARetryTheScreenOpenedInTheCountdownOpensItAgain() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        state.value = CrashAlertState.Countdown(30)
        screens.show(app, run)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        assertEquals("Not over the alert", 1, poster.screensOpened)
        screens.leave(app)
        assertEquals(2, poster.screensOpened)
    }

    @Test
    fun withoutNotificationsTheScreenOpenedByALateTurnIsNotTheLastOne() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(1)
        screens.turn(app)
        assertEquals(1, poster.screensOpened)
        screens.show("The lock screen", run)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        assertEquals("Not over the alert", 1, poster.screensOpened)
        screens.leave("The lock screen")
        assertEquals(2, poster.screensOpened)
    }

    @Test
    fun anAlertSeenOnceDoesNotWaitWhenItIsCovered() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, null)
        state.value = CrashAlertState.Countdown(30)
        screens.show(app, run)
        screens.show(app, null)
        assertEquals("Without waiting for the next second", listOf("show first"), poster.calls)
    }

    @Test
    fun aScreenThatOpensWithoutTheAlertDoesNotTakeItsNoticeAway() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(30)
        screens.show(app, null)
        assertEquals(CrashAlertState.Countdown(30), poster.alert)
    }

    @Test
    fun theNextAlertSoundsAgain() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Idle
        run = AlertRunId("second")
        state.value = CrashAlertState.Countdown(30)
        assertEquals(listOf("show first", "clear", "show second"), poster.calls)
    }

    @Test
    fun withoutNotificationsAndWithTheAlertInFrontNoOtherScreenIsOpened() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        screens.show(app, run)
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(0, poster.screensOpened)
        screens.leave(app)
        assertEquals(1, poster.screensOpened)
    }

    @Test
    fun aResultInFrontIsLeftQuietlyAndSaidAloudOnLeaving() = runTest(UnconfinedTestDispatcher()) {
        start()
        screens.show(app, run)
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosFailed
        assertEquals(listOf<CrashAlertState>(CrashAlertState.SosFailed), poster.quietResults)
        assertEquals(emptyList<CrashAlertState>(), poster.results)

        screens.leave(app)
        screens.show(app, run)
        screens.leave(app)
        assertEquals("Once", listOf<CrashAlertState>(CrashAlertState.SosFailed), poster.results)
        assertEquals(1, poster.quietResults.size)
    }

    @Test
    fun aNoticeLeftByAnEarlierProcessIsRemoved() = runTest(UnconfinedTestDispatcher()) {
        start()
        assertNull(poster.alert)
    }

    @Test
    fun theCountdownIsShownAndFollowed() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(30)
        assertEquals(CrashAlertState.Countdown(30), poster.alert)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(CrashAlertState.Countdown(29), poster.alert)
        state.value = CrashAlertState.SosSending
        assertEquals(CrashAlertState.SosSending, poster.alert)
        assertEquals("The notification is enough", 0, poster.screensOpened)
    }

    @Test
    fun cancellingRemovesItAndLeavesNoResult() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Idle
        assertNull(poster.alert)
        assertEquals(emptyList<CrashAlertState>(), poster.results)
    }

    @Test
    fun theResultOfARealAlertOutlivesIt() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosFailed
        state.value = CrashAlertState.Idle
        assertNull(poster.alert)
        assertEquals(listOf<CrashAlertState>(CrashAlertState.SosFailed), poster.results)
    }

    @Test
    fun theRetriesAreShownAndAnUnconfirmedSosIsAResult() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.SosSending
        state.value = CrashAlertState.SosRetryPending
        assertEquals("With its Cancel", CrashAlertState.SosRetryPending, poster.alert)

        state.value = CrashAlertState.SosUnconfirmed
        assertNull(poster.alert)
        assertEquals(listOf<CrashAlertState>(CrashAlertState.SosUnconfirmed), poster.results)
    }

    @Test
    fun theResultOfATestGoesAwayWithIt() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.SosSent(isSimulation = true)
        assertEquals(CrashAlertState.SosSent(isSimulation = true), poster.alert)
        state.value = CrashAlertState.Idle
        assertNull(poster.alert)
        assertEquals(emptyList<CrashAlertState>(), poster.results)
    }

    @Test
    fun oneRefusedNotificationDoesNotSilenceTheRest() = runTest(UnconfinedTestDispatcher()) {
        start()
        poster.failures = 1
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(CrashAlertState.Countdown(29), poster.alert)
    }

    @Test
    fun withoutNotificationsTheScreenIsOpenedOncePerAlert() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)
        assertEquals(1, poster.screensOpened)

        state.value = CrashAlertState.Idle
        state.value = CrashAlertState.Countdown(30)
        assertEquals(2, poster.screensOpened)
    }

    @Test
    fun anAlertThatReplacesAnotherIsAnnouncedAsNew() = runTest(UnconfinedTestDispatcher()) {
        start()
        state.value = CrashAlertState.Countdown(9, isSimulation = true)
        state.value = CrashAlertState.Countdown(8, isSimulation = true)
        poster.calls.clear()

        run = AlertRunId("second")
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)

        // An update would be silent and would not open the full screen: it has to be a new one.
        assertEquals(listOf("clear", "show second", "show second"), poster.calls)
    }

    @Test
    fun withoutNotificationsAnAlertThatReplacesAnotherOpensTheScreenAgain() = runTest(UnconfinedTestDispatcher()) {
        poster.allowed = false
        start()
        state.value = CrashAlertState.Countdown(9, isSimulation = true)
        run = AlertRunId("second")
        state.value = CrashAlertState.Countdown(30)
        state.value = CrashAlertState.Countdown(29)

        assertEquals(2, poster.screensOpened)
    }
}
