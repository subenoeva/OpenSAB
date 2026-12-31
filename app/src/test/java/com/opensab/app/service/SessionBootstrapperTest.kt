package com.opensab.app.service

import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SessionBootstrapperTest {

    private val mac = "02:00:00:00:00:AB"
    private val other = "02:00:00:00:00:CD"

    private class RecordingLauncher : SessionLauncher {
        val calls = mutableListOf<String>()
        override fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?) {
            calls += "start $macAddress $origin"
        }
        override fun startIfFirst(macAddress: String, origin: SessionOrigin) {
            calls += "startIfFirst $macAddress $origin"
        }
        override fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId?) {
            calls += "stop $origin"
        }

        override fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId) = error("Nobody here recovers a link")
    }

    private val launcher = RecordingLauncher()
    private var activityLaunches = 0

    private fun bootstrapper(
        scope: CoroutineScope,
        overlay: Boolean = true,
        launchSucceeds: Boolean = true
    ) = SessionBootstrapper(
        launcher = launcher,
        overlayGranted = { overlay },
        launchActivity = { activityLaunches++; launchSucceeds },
        scope = scope,
        claimTimeout = 5.seconds
    )

    @Test
    fun withoutTheOverlayPermissionTheReceiverStartsTheSessionDirectly() = runTest {
        val b = bootstrapper(backgroundScope, overlay = false)

        b.connect(mac)

        assertEquals(0, activityLaunches)
        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun withTheOverlayTheStartWaitsForTheVisibleActivity() = runTest {
        val b = bootstrapper(backgroundScope)

        b.connect(mac)

        assertEquals(1, activityLaunches)
        assertEquals(emptyList<String>(), launcher.calls)
        assertTrue(b.startClaimed())
        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun aLaunchTheSystemRefusesFallsBackToTheDirectStart() = runTest {
        val b = bootstrapper(backgroundScope, launchSucceeds = false)

        b.connect(mac)

        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
        assertFalse(b.startClaimed())
    }

    /** Android 14 blocks a background launch in silence: no exception, the activity never comes. */
    @Test
    fun anActivityThatNeverArrivesDoesNotCostTheSession() = runTest {
        val b = bootstrapper(backgroundScope)
        b.connect(mac)

        advanceAndRun(4.seconds)
        assertEquals(emptyList<String>(), launcher.calls)
        advanceAndRun(1.seconds + 1.milliseconds)

        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun anActivityArrivingAfterTheFallbackDoesNotStartASecondTime() = runTest {
        val b = bootstrapper(backgroundScope)
        b.connect(mac)
        advanceAndRun(6.seconds)

        assertFalse(b.startClaimed())
        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun aClaimedStartDisarmsTheFallback() = runTest {
        val b = bootstrapper(backgroundScope)
        b.connect(mac)
        b.startClaimed()

        advanceAndRun(10.seconds)

        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun theProbeDoesNotTakeThePlaceOfAPendingStart() = runTest {
        val b = bootstrapper(backgroundScope)
        b.connect(mac)

        assertFalse(b.connectIfFirst(other))
        assertEquals(1, activityLaunches)
        b.startClaimed()

        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun aLaterBroadcastTakesThePlaceOfTheProbe() = runTest {
        val b = bootstrapper(backgroundScope)
        assertTrue(b.connectIfFirst(other))

        b.connect(mac)
        b.startClaimed()
        advanceAndRun(10.seconds)

        assertEquals(listOf("start $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun aProbeWaitingForItsActivityIsStillConditional() = runTest {
        val b = bootstrapper(backgroundScope)
        b.connectIfFirst(mac)
        launcher.start(mac, SessionOrigin.SCANNER, null)
        launcher.stop(SessionOrigin.DASHBOARD)

        advanceAndRun(6.seconds)

        assertEquals(listOf("start $mac SCANNER", "stop DASHBOARD", "startIfFirst $mac RECEIVER"), launcher.calls)
    }

    @Test
    fun theProbeAsksOnlyIfFirst() = runTest {
        bootstrapper(backgroundScope).run { connectIfFirst(mac); startClaimed() }
        bootstrapper(backgroundScope).connectIfFirst(mac)
        advanceAndRun(6.seconds)
        bootstrapper(backgroundScope, overlay = false).connectIfFirst(mac)
        bootstrapper(backgroundScope, launchSucceeds = false).connectIfFirst(mac)

        assertEquals(List(4) { "startIfFirst $mac RECEIVER" }, launcher.calls)
    }

    private fun TestScope.advanceAndRun(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }
}
