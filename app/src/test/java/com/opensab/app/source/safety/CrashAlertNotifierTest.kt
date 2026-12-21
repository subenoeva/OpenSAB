package com.opensab.app.source.safety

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

    private val state = MutableStateFlow<CrashAlertState>(CrashAlertState.Idle)
    private val poster = RecordingPoster()

    private class RecordingPoster : CrashAlertNotifier.Poster {
        var allowed = true
        var failures = 0
        var alert: CrashAlertState? = CrashAlertState.Countdown(3)
        val results = mutableListOf<CrashAlertState>()
        var screensOpened = 0
        override fun createChannel() = Unit
        override fun canPost() = allowed
        override fun showAlert(state: CrashAlertState) {
            if (failures > 0) {
                failures--
                error("The system refused the notification")
            }
            alert = state
        }

        override fun clearAlert() {
            alert = null
        }

        override fun showResult(state: CrashAlertState) {
            results += state
        }

        override fun openAlertScreen() {
            screensOpened++
        }
    }

    private fun TestScope.start() = CrashAlertNotifier(state, poster, backgroundScope).start()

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
}
