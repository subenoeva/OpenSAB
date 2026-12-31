package com.opensab.app.e2e

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.audio.Cue
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.ride.Fix
import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.session.LinkRecoveryPolicy
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.input.ScreenGrant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A link that drops in the middle of a ride, on the real graph: what the rider notices, and what not. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkRecoveryE2eTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /** Connected for long enough to have been announced, with music on and the crash alert set up. */
    private inner class Ride(private val test: TestScope) {
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 64)
        var subscriptions = 0
        val idles = mutableListOf<Int>()
        val states = mutableListOf<SabSessionState>()
        val harness = SessionHarness(
            test.backgroundScope,
            linkSettle = 3.seconds,
            crashClockMillis = { test.testScheduler.currentTime },
            recovery = LinkRecoveryPolicy.ANDROID,
            accelerometer = AccelerometerSource { samples.onStart { subscriptions++ } },
        )
        val state: SabSessionState get() = harness.sessions.state.value
        val linkCues: List<Cue> get() = harness.cuePlayer.played.filter { it == Cue.LINK_UP || it == Cue.LINK_DOWN }

        suspend fun begin() {
            harness.settings.updateSettings {
                it.copy(
                    autoPauseMusicOnDisconnect = true,
                    safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222"),
                )
            }
            test.backgroundScope.launch { harness.sessionController.idle.collect { idles += it } }
            test.backgroundScope.launch { harness.sessions.state.collect { states += it } }
            harness.connect().getOrThrow()
            harness.media.setStatus(PlaybackStatus.PLAYING)
            harness.handOverScreen()
            after(5.seconds)
            assertEquals(listOf(Cue.LINK_UP), linkCues)
        }

        fun after(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }

        suspend fun cut(length: Duration) {
            harness.dropLink()
            after(length)
            harness.comeBack()
            test.runCurrent()
        }

        fun feel(totalG: Double) {
            samples.tryEmit(AccelSample(0.0, 0.0, totalG * CrashDetector.STANDARD_GRAVITY, test.testScheduler.currentTime))
            test.runCurrent()
        }

        fun assertRecovered() {
            assertTrue("got: $state", state is SabSessionState.Connected)
            assertEquals(2L, harness.sessions.activeLink?.sessionId)
            assertTrue("nobody was told it ended", states.drop(1).none { it is SabSessionState.Disconnected || it is SabSessionState.Error })
            assertEquals(emptyList<Int>(), idles)
        }
    }

    private suspend fun TestScope.ride() = Ride(this).also { it.begin() }

    @Test
    fun aFourSecondCutGoesUnnoticed() = runTest {
        val ride = ride()

        ride.cut(4.seconds)
        ride.after(10.seconds)

        ride.assertRecovered()
        assertEquals(0, ride.harness.media.pauseCount)
        assertEquals(0, ride.harness.media.playCount)
        assertEquals(listOf(Cue.LINK_UP), ride.linkCues)
        assertTrue(
            "the new session asks for the screen",
            ride.harness.linked.frames.any { it.commandId == CommandId.REQUEST_SAB_MODE.value }
        )
    }

    @Test
    fun aCallKeepsItsIdentityThroughARecovery() = runTest {
        val ride = ride()
        CallNotificationDriver(ride.harness.callBus).post("Ana")
        ride.after(1.seconds)
        val before = ride.harness.calls.activeCall.value!!

        ride.cut(4.seconds)
        ride.after(1.seconds)

        ride.assertRecovered()
        assertEquals(before, ride.harness.calls.activeCall.value)
    }

    @Test
    fun aFifteenSecondCutPausesAndComesBack() = runTest {
        val ride = ride()

        ride.harness.dropLink()
        ride.after(9_999.milliseconds)
        assertEquals(0, ride.harness.media.pauseCount)
        ride.after(1.milliseconds)
        assertEquals("when the grace is over", 1, ride.harness.media.pauseCount)
        ride.after(5.seconds)
        ride.harness.comeBack()
        ride.after(3.seconds)

        ride.assertRecovered()
        assertEquals(1, ride.harness.media.pauseCount)
        assertEquals(1, ride.harness.media.playCount)
        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN, Cue.LINK_UP), ride.linkCues)
    }

    @Test
    fun aMinuteWithoutTheMotorcycleEndsTheSession() = runTest {
        val ride = ride()

        ride.harness.dropLink()
        ride.after(59.seconds)
        assertTrue("got: ${ride.state}", (ride.state as? SabSessionState.Connecting)?.recovering == true)
        assertEquals(1, ride.samples.subscriptionCount.value)
        ride.after(2.seconds)

        assertEquals(SabSessionState.Disconnected, ride.state)
        assertEquals(1, ride.idles.size)
        assertEquals(1, ride.harness.media.pauseCount)
        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), ride.linkCues)
        assertEquals("nobody listens for a crash any more", 0, ride.samples.subscriptionCount.value)
        assertEquals("the ride is closed", 0, ride.harness.ridePositions.active)
    }

    @Test
    fun aThirtySecondCutIsStillOneRide() = runTest {
        val ride = ride()
        ride.travel(fromSecond = 0)

        ride.cut(30.seconds)
        ride.travel(fromSecond = 40)
        ride.harness.disconnect()
        runCurrent()

        ride.harness.rideStore.flush()
        assertEquals(2, ride.harness.rideStore.rides.value.single().segmentIds.size)
    }

    private suspend fun Ride.travel(fromSecond: Int) = repeat(10) {
        harness.ridePositions.emit(
            Fix(
                timeMillis = 1_781_429_400_000L + (fromSecond + it) * 1_000L,
                latitude = 42.5,
                longitude = -8.8 + (fromSecond + it) * 10.0 / 82_000.0,
                speedMps = 10.0,
                horizontalAccuracyMeters = 4.0,
            )
        )
        after(Duration.ZERO)
    }

    @Test
    fun aLateModeHuKeepsTheScreen() = runTest {
        val ride = ride()
        ride.cut(4.seconds)

        ride.harness.linked.grantSabMode()
        ride.after(200.milliseconds)
        ride.harness.linked.returnToHuMode()
        ride.after(1.seconds)

        assertEquals(ScreenGrant.CONFIRMED, ride.harness.inputDispatcher.screenGrant.value)
        assertEquals(DashboardMode.SAB_MODE, ride.harness.inputDispatcher.currentMode.value)
    }

    @Test
    fun aRealModeHuGivesItBack() = runTest {
        val ride = ride()
        ride.cut(4.seconds)

        ride.harness.linked.grantSabMode()
        ride.after(3.seconds)
        assertEquals(ScreenGrant.CONFIRMED, ride.harness.inputDispatcher.screenGrant.value)
        ride.harness.linked.returnToHuMode()
        ride.after(1.seconds)

        assertEquals(ScreenGrant.NONE, ride.harness.inputDispatcher.screenGrant.value)
    }

    @Test
    fun theClockRunsAcrossTwoRecoveries() = runTest {
        val ride = ride()

        repeat(2) {
            ride.cut(4.seconds)
            ride.after(15.seconds)
        }
        assertEquals(3L, ride.harness.sessions.activeLink?.sessionId)
        assertEquals(0, ride.harness.cts.stopCount)
        ride.harness.disconnect()
        ride.after(1.seconds)

        assertEquals(1, ride.harness.cts.startCount)
        assertEquals(1, ride.harness.cts.stopCount)
    }

    @Test
    fun projectionFailuresNeverCloseTheSession() = runTest {
        for (silent in listOf(true, false)) {
            val ride = ride()
            val painted = ride.harness.btu.frames.size
            if (silent) {
                ride.harness.btu.silentCommands = CommandId.entries.map { it.value }.toSet()
            } else {
                ride.harness.btu.receiptStatusFor = { 0x04 }
            }

            repeat(10) {
                ride.harness.media.emitPlaying(it)
                ride.after(3.seconds)
            }

            assertTrue("silent=$silent: something was written", ride.harness.btu.frames.size > painted)
            assertTrue("silent=$silent, got: ${ride.state}", ride.state is SabSessionState.Connected)
            assertTrue("silent=$silent", ride.states.none { (it as? SabSessionState.Connecting)?.recovering == true })
            assertEquals(1L, ride.harness.sessions.activeLink?.sessionId)
        }
    }

    @Test
    fun aCrashDuringTheCutIsReported() = runTest {
        val ride = ride()

        ride.harness.dropLink()
        ride.after(8.seconds)
        ride.feel(8.0)
        repeat(11) {
            ride.after(500.milliseconds)
            ride.feel(1.0)
        }

        assertTrue(
            "got: ${ride.harness.crashAlertController.state.value}",
            ride.harness.crashAlertController.state.value is CrashAlertState.Countdown
        )
        assertEquals(1, ride.subscriptions)
    }

    @Test
    fun theWatchSurvivesTheWholeRecovery() = runTest {
        val ride = ride()
        assertEquals("before", 1, ride.samples.subscriptionCount.value)

        ride.harness.dropLink()
        repeat(15) {
            ride.after(1.seconds)
            assertEquals("during", 1, ride.samples.subscriptionCount.value)
        }
        ride.harness.comeBack()
        ride.after(5.seconds)
        ride.assertRecovered()
        assertEquals("after", 1, ride.samples.subscriptionCount.value)
        assertEquals("it was never restarted", 1, ride.subscriptions)

        ride.after(10.seconds)
        ride.harness.dropLink()
        ride.after(61.seconds)
        assertEquals("without the motorcycle", 0, ride.samples.subscriptionCount.value)
    }

    @Test
    fun stoppingAtTwentySecondsEndsIt() = runTest {
        val ride = ride()

        ride.harness.dropLink()
        ride.after(20.seconds)
        ride.harness.sessionLauncher.stopRecovering(SessionOrigin.DASHBOARD, checkNotNull(ride.state.attempt))
        ride.after(1.seconds)

        assertEquals(SabSessionState.Disconnected, ride.state)
        assertEquals(1, ride.idles.size)
        ride.harness.comeBack()
        ride.after(60.seconds)
        assertEquals("and nobody goes on trying", SabSessionState.Disconnected, ride.state)
    }
}
