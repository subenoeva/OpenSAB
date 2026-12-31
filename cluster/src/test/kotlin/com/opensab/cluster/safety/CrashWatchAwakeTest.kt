package com.opensab.cluster.safety

import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerInfo
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.InterruptionOutcome
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import com.opensab.sab.session.expectRecoveryForTest
import com.opensab.sab.session.markRecoveryForTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The accelerometer does not wake the phone, so what is watched for has to keep it awake, and only that. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashWatchAwakeTest {

    private val lines = mutableListOf<String>()
    private val sink = LogSink { priority, _, message, args ->
        val line = message.orEmpty().format(Locale.ROOT, *args)
        if (priority >= Log.INFO && !line.startsWith("SabSession")) lines += line
    }

    @Before
    fun listenToTheLog() = Log.install(sink)

    @After
    fun stopListening() = Log.uninstall(sink)

    /** A platform lock: it ends by itself at its timeout, and must never be asked for without one. */
    private class Locks(private val now: () -> Long) {
        private inner class Lock(val expiresAt: Long) : AutoCloseable {
            var open = true
            override fun close() {
                open = false
            }
        }

        private val taken = mutableListOf<Lock>()
        var refuse = false
        val timeouts = mutableListOf<Long>()
        val held: Int get() = taken.count { it.open && now() < it.expiresAt }
        val unreleased: Int get() = taken.count { it.open }

        fun take(timeoutMillis: Long): AutoCloseable {
            check(!refuse) { "no lock today" }
            timeouts += timeoutMillis
            return Lock(now() + timeoutMillis).also { taken += it }
        }
    }

    private class Rig(private val test: TestScope, sensor: AccelerometerInfo? = AccelerometerInfo(16.0, 3_000, 300)) {
        val now: Long get() = test.testScheduler.currentTime
        var slept = 0L
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 64)
        var stream: Flow<AccelSample> = samples
        var collectors = 0
        var subscriptions = 0
        private var opened = 0L
        val settings = MutableStateFlow(CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222"))
        val watch = Locks { now }
        val impact = Locks { now }
        val monitorScope = CoroutineScope(
            test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext.job)
        )
        var sent = 0
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent++
                    return true
                }
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { now },
            currentSettings = { settings.value },
        )
        val participant = CrashDetectionParticipant(
            controller = controller,
            settings = settings,
            accelerometerSource = object : AccelerometerSource {
                override fun samples() = stream.onStart { collectors++; subscriptions++ }.onCompletion { collectors-- }
                override fun describe() = sensor
            },
            monitorScope = monitorScope,
            clock = PhoneClock(elapsedMillis = { now }, awakeMillis = { now - slept }),
            holdAwake = impact::take,
            holdAwakeWhileWatching = watch::take,
        )

        fun open(recovering: Boolean = false): SabSession = SabSession(
            id = ++opened,
            macAddress = "02:00:00:00:00:AB",
            origin = SessionOrigin.RECEIVER,
            parent = test.backgroundScope.coroutineContext,
            stallThreshold = null,
            onCloseRequested = { _, _ -> },
        ).also {
            if (recovering) it.markRecoveryForTest()
            participant.onSessionStarted(it)
            test.runCurrent()
        }

        suspend fun close(session: SabSession, reason: CloseReason = CloseReason.LINK_LOST) {
            participant.onSessionClosing(session)
            session.closeForTest(reason)
            test.runCurrent()
        }

        /** The link drops, and another session is expected to follow. */
        suspend fun lose(session: SabSession) {
            session.expectRecoveryForTest()
            close(session)
        }

        fun tell(outcome: InterruptionOutcome) {
            participant.onInterruption(outcome)
            test.runCurrent()
        }

        fun feel(totalG: Double, takenAt: Long = now) {
            samples.tryEmit(AccelSample(0.0, 0.0, totalG * CrashDetector.STANDARD_GRAVITY, takenAt))
            test.runCurrent()
        }

        fun ride(millis: Long, stepMillis: Long = 500) {
            repeat((millis / stepMillis).toInt()) {
                test.advanceTimeBy(stepMillis)
                feel(1.0)
            }
        }

        fun assertNothingHeld(why: String) {
            assertEquals("$why: watch lock", 0, watch.unreleased)
            assertEquals("$why: impact lock", 0, impact.unreleased)
            assertEquals("$why: sensor", 0, collectors)
        }
    }

    @Test
    fun theProcessorIsHeldForAsLongAsTheRideLastsAndAlwaysWithALimit() = runTest {
        val rig = Rig(this)
        val session = rig.open()

        repeat(180) {
            advanceTimeBy(60_000)
            rig.feel(1.0)
            assertEquals("minute $it", 1, rig.watch.held)
            assertEquals("minute $it", 1, rig.watch.unreleased)
        }

        assertEquals(setOf(CrashDetectionParticipant.AWAKE_SLICE_MILLIS), rig.watch.timeouts.toSet())
        rig.close(session)
        rig.assertNothingHeld("closed")
    }

    @Test
    fun everyWayOfEndingASessionGivesTheProcessorBack() {
        for (reason in CloseReason.entries) runTest {
            val rig = Rig(this)
            val session = rig.open()
            rig.ride(10_000)
            assertEquals(1, rig.watch.held)

            rig.close(session, reason)

            rig.assertNothingHeld("$reason")
        }
    }

    @Test
    fun turningDetectionOffGivesTheProcessorBackAndOnTakesItAgain() = runTest {
        val rig = Rig(this)
        rig.open()

        rig.settings.value = rig.settings.value.copy(enabled = false)
        runCurrent()
        rig.assertNothingHeld("off")
        advanceTimeBy(CrashDetectionParticipant.AWAKE_RENEWAL_MILLIS * 3)
        rig.assertNothingHeld("still off")

        rig.settings.value = rig.settings.value.copy(enabled = true)
        runCurrent()
        assertEquals(1, rig.watch.held)

        rig.settings.value = rig.settings.value.copy(emergencyContactPhone = "")
        runCurrent()
        rig.assertNothingHeld("nobody to tell")
    }

    @Test
    fun withDetectionOffTheProcessorIsNeverHeldNorAnythingAwaited() = runTest {
        val rig = Rig(this)
        rig.settings.value = rig.settings.value.copy(enabled = false)
        val session = rig.open()
        rig.close(session)

        rig.assertNothingHeld("never on")
        assertEquals(emptyList<Long>(), rig.watch.timeouts)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun aSensorThatFailsOrIsNotThereGivesTheProcessorBack() {
        for (missing in listOf(true, false)) runTest {
            val rig = Rig(this)
            rig.stream = if (missing) emptyFlow() else rig.samples.onEach { error("sensor died") }
            val session = rig.open()
            rig.feel(1.0)

            rig.assertNothingHeld("failed")
            rig.close(session)
            rig.assertNothingHeld("failed and closed")
        }
    }

    @Test
    fun theEndOfTheProcessScopeGivesTheProcessorBack() = runTest {
        val rig = Rig(this)
        rig.open()

        rig.monitorScope.cancel()
        runCurrent()

        rig.assertNothingHeld("scope gone")
    }

    @Test
    fun aSessionFoundClosedStopsRenewingTheLockAndNotTheWatch() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        session.closeForTest(CloseReason.LINK_LOST)

        advanceTimeBy(CrashDetectionParticipant.AWAKE_SLICE_MILLIS)
        runCurrent()

        assertEquals("the lock ran out by itself", 0, rig.watch.held)
        assertEquals(1, rig.watch.timeouts.size)
        assertEquals("the watch goes on as it always did", 1, rig.collectors)
        assertEquals(1, lines.count { "Not renewing" in it })
    }

    @Test
    fun comingBackWithAnImpactPendingRenewsTheLock() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0)
        rig.close(session)
        rig.open()

        assertEquals(2, rig.watch.timeouts.size)
        assertEquals(1, rig.watch.unreleased)
    }

    @Test
    fun theWatchGoesOnWhileTheLinkIsRecovered() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.ride(10_000)

        rig.lose(session)
        assertEquals("during the cut", 1, rig.collectors)
        rig.ride(10_000)
        rig.tell(InterruptionOutcome.GRACE_EXPIRED)
        rig.ride(20_000)
        val restored = rig.open(recovering = true)
        rig.tell(InterruptionOutcome.RESTORED)
        rig.ride(10_000)

        assertEquals(1, rig.collectors)
        assertEquals("one watch from the first session on", 1, rig.subscriptions)
        assertEquals(1, lines.count { "Crash watch started" in it })
        rig.close(restored)
        rig.assertNothingHeld("closed for good")
    }

    @Test
    fun aSessionThatIsNoRecoveryStartsTheWatchAgain() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())

        rig.open()

        assertEquals(1, rig.collectors)
        assertEquals(2, rig.subscriptions)
    }

    @Test
    fun theWakeLockIsRenewedDuringARecovery() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        advanceTimeBy(CrashDetectionParticipant.AWAKE_RENEWAL_MILLIS - 5_000)
        rig.lose(session)
        assertEquals(1, rig.watch.timeouts.size)

        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(2, rig.watch.timeouts.size)
        assertEquals(1, rig.watch.unreleased)
    }

    @Test
    fun aSlowCloseDoesNotStopTheRenewals() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        session.expectRecoveryForTest()
        session.closeForTest(CloseReason.LINK_LOST)

        advanceTimeBy(CrashDetectionParticipant.AWAKE_RENEWAL_MILLIS)
        runCurrent()
        assertEquals(2, rig.watch.timeouts.size)

        rig.participant.onSessionClosing(session)
        advanceTimeBy(CrashDetectionParticipant.AWAKE_RENEWAL_MILLIS)
        runCurrent()
        assertEquals(3, rig.watch.timeouts.size)
        assertEquals(1, rig.collectors)
    }

    @Test
    fun anImpactDuringTheCutRaisesTheAlert() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())
        rig.ride(8_000)

        rig.feel(8.0)
        rig.ride(5_500)

        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        assertEquals("still watching", 1, rig.collectors)
    }

    @Test
    fun anImpactAtTheEndOfTheWindowIsStillConfirmed() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())
        rig.ride(55_000)
        rig.feel(8.0)
        rig.ride(4_500)

        rig.tell(InterruptionOutcome.ENDED)
        assertEquals(1, rig.collectors)
        rig.ride(1_000)

        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        assertEquals("nothing left to watch for", 0, rig.collectors)
    }

    @Test
    fun theLingerStartsWhenTheRecoveryEnds() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())
        rig.ride(55_000)
        rig.feel(8.0)
        advanceTimeBy(5_000)
        rig.tell(InterruptionOutcome.ENDED)

        advanceTimeBy(CrashDetectionParticipant.LINGER_MILLIS - 1)
        runCurrent()
        assertEquals(1, rig.collectors)
        advanceTimeBy(1)
        runCurrent()

        rig.assertNothingHeld("lingered")
    }

    @Test
    fun anEndWithoutAnImpactStopsTheWatchAtOnce() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())
        rig.ride(60_000)
        assertEquals(1, rig.collectors)

        rig.tell(InterruptionOutcome.ENDED)

        rig.assertNothingHeld("ended")
    }

    @Test
    fun aRecoveryAttemptThatFailsDoesNotStopTheWatch() = runTest {
        val rig = Rig(this)
        rig.lose(rig.open())
        rig.ride(5_000)

        rig.lose(rig.open(recovering = true))

        assertEquals(1, rig.collectors)
        assertEquals(1, rig.subscriptions)
        rig.tell(InterruptionOutcome.ENDED)
        rig.assertNothingHeld("ended")
    }

    @Test
    fun aSimulationIsStillCancelledWhenTheLinkDrops() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)

        rig.lose(session)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
        assertEquals("the watch itself goes on", 1, rig.collectors)
    }

    @Test
    fun aRefusedLockDoesNotStopTheWatchAndIsAskedForAgain() = runTest {
        val rig = Rig(this)
        rig.watch.refuse = true
        rig.open()
        assertEquals(1, rig.collectors)
        assertTrue(lines.any { "processor held awake: no" in it })

        rig.watch.refuse = false
        advanceTimeBy(CrashDetectionParticipant.AWAKE_RENEWAL_MILLIS)
        runCurrent()

        assertEquals(1, rig.watch.held)
    }

    @Test
    fun theLockOfAnImpactLivesApartFromTheOneOfTheWatch() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0)
        assertEquals(1, rig.watch.held)
        assertEquals(1, rig.impact.held)

        rig.close(session)
        assertEquals(1, rig.watch.held)
        rig.ride(5_500)

        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        assertEquals(0, rig.watch.unreleased)
        assertEquals("handed over to the countdown", 1, rig.impact.held)
        advanceTimeBy(1_000)
        runCurrent()
        rig.assertNothingHeld("countdown on its own")
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(1, rig.sent)
    }

    @Test
    fun anOrdinaryRideLeavesTwoLines() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.ride(600_000)
        rig.close(session)

        assertEquals(
            listOf(
                "Crash watch started: sensor range 16.0 g, sensor memory 3000 samples (300 reserved), " +
                    "processor held awake: yes",
                "Crash watch ended after 600 s: 1200 samples, longest gap 500 ms, 0 gaps over 1000 ms, " +
                    "latest arrival 0 ms late, processor held awake 600 s, asleep 0 ms",
            ),
            lines,
        )
    }

    @Test
    fun longGapsAreWarnedAboutOnceAndCounted() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.ride(1_000)
        repeat(3) {
            advanceTimeBy(4_000)
            rig.feel(1.0)
        }
        rig.slept = 12_000
        advanceTimeBy(700)
        rig.feel(1.0, takenAt = rig.now - 300)
        rig.close(session)

        assertEquals(1, lines.count { "no samples for 4000 ms" in it })
        val end = lines.last()
        assertTrue(end, "longest gap 4000 ms, 3 gaps" in end)
        assertTrue(end, "300 ms late" in end)
        assertTrue(end, "asleep 12000 ms" in end)
    }

    @Test
    fun aSensorThatCannotMeasureTheThresholdIsNoted() = runTest {
        val rig = Rig(this, AccelerometerInfo(4.0, 0, 0))
        rig.settings.value = rig.settings.value.copy(sensitivity = CrashSensitivity.HIGH)
        rig.open()
        assertTrue(lines.none { "below" in it })

        rig.settings.value = rig.settings.value.copy(sensitivity = CrashSensitivity.NORMAL)
        runCurrent()

        assertEquals(1, lines.count { "up to 4.0 g per axis, below the 4.5 g" in it })
        assertEquals("the threshold stays as chosen", 1, rig.collectors)
    }
}
