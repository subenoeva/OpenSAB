package com.opensab.cluster.safety

import com.opensab.cluster.cancelShown
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertControllerHardeningTest {

    private val silentCues = object : CuePlayer {
        override fun play(cue: Cue) = Unit
    }

    private val settings = CrashAlertSettings(
        enabled = true,
        emergencyContactPhone = "+34600111222",
        countdownSeconds = 15,
    )

    private class RecordingSmsSender : SmsSender {
        val sent = mutableListOf<String>()
        override suspend fun send(recipientNumber: String, text: String): Boolean {
            sent += recipientNumber
            return true
        }
    }

    @Test
    fun cancellingDuringLocationLookupNeverDispatchesSms() = runTest {
        val sms = RecordingSmsSender()
        val lookupStarted = CompletableDeferred<Unit>()
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            lastKnownPosition = {
                lookupStarted.complete(Unit)
                kotlinx.coroutines.delay(2_000L)
                42.0 to -8.0
            },
            resultDisplayMillis = 1_000L,
        )

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue("Location lookup must be in progress", lookupStarted.isCompleted)

        controller.cancelShown()
        advanceTimeBy(CrashAlertController.LOCATION_LOOKUP_TIMEOUT_MILLIS + 1_000L)
        runCurrent()

        assertEquals(emptyList<String>(), sms.sent)
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun cancellationArrivingAfterLocationLookupReturnsStillBlocksSms() = runTest {
        val sms = RecordingSmsSender()
        lateinit var controller: CrashAlertController
        controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            // The rider's press lands on another thread as the lookup returns, before the message
            // is handed to the SMS sender.
            lastKnownPosition = {
                controller.cancelShown()
                42.0 to -8.0
            },
            resultDisplayMillis = 1_000L,
        )

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(emptyList<String>(), sms.sent)
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun secondRealAlertWithinCooldownIsIgnoredAndAcceptedOnceCooldownElapses() = runTest {
        val sms = RecordingSmsSender()
        var nowMillis = 1_000_000L
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            currentSettings = { settings },
            resultDisplayMillis = 1_000L,
            postSosCooldownMillis = 60_000L,
            clockMillis = { testScheduler.currentTime + nowMillis },
        )

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(1, sms.sent.size)
        assertEquals(CrashAlertState.SosSent(isSimulation = false), controller.state.value)
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        nowMillis += 30_000L
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        controller.startCountdown(isSimulation = true)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = true), controller.state.value)
        controller.cancelShown()

        nowMillis += 29_000L
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)
    }

    @Test
    fun failureBeforeCommitDoesNotStartCooldown() = runTest {
        var nowMillis = 0L
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = false

                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit,
                ) = SmsSendResult.FAILED
            },
            cuePlayer = silentCues,
            currentSettings = { settings },
            resultDisplayMillis = 1_000L,
            postSosCooldownMillis = 60_000L,
            clockMillis = { testScheduler.currentTime + nowMillis },
        )

        controller.startCountdown(isSimulation = false)
        advanceTimeBy(16_000L)
        runCurrent()
        assertEquals(CrashAlertState.SosRetryPending, controller.state.value)
        assertTrue(controller.cancelShown())

        nowMillis += 1_000L
        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(15, isSimulation = false), controller.state.value)
    }

    @Test
    fun synchronousDispatchRejectionAllowsAnotherSosWithinCooldown() = runTest {
        var dispatchAttempts = 0
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = error("Expected guarded send")

                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit,
                ): SmsSendResult {
                    if (!tryCommit()) return SmsSendResult.FAILED
                    if (++dispatchAttempts > 1) return SmsSendResult.SENT
                    return try {
                        throw SecurityException("SEND_SMS permission revoked")
                    } catch (_: SecurityException) {
                        onDispatchRejected()
                        SmsSendResult.FAILED
                    }
                }
            },
            cuePlayer = silentCues,
            currentSettings = { settings },
            resultDisplayMillis = 1_000L,
            clockMillis = { testScheduler.currentTime },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(1, dispatchAttempts)
        assertEquals(CrashAlertState.SosRetryPending, controller.state.value)

        assertTrue(controller.cancelShown())
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(2, dispatchAttempts)
        assertEquals(CrashAlertState.SosSent(), controller.state.value)
    }

    @Test
    fun cancellingWhileCommittedSmsAwaitsResultKeepsAlertAndCooldown() = runTest {
        val dispatched = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Boolean>()
        val cues = mutableListOf<Cue>()
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    dispatched.complete(Unit)
                    return result.await()
                }
            },
            cuePlayer = object : CuePlayer {
                override fun play(cue: Cue) { cues += cue }
            },
            currentSettings = { settings },
            resultDisplayMillis = 1_000L,
            clockMillis = { testScheduler.currentTime },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue(dispatched.isCompleted)

        assertEquals(false, controller.cancelShown())
        val page = CrashCountdownPageProvider(controller, englishClusterText)
        assertEquals(IconId.IC_NONE, page.render(1).leftActionIconId)
        assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))
        assertEquals(CrashAlertState.SosSending, controller.state.value)
        assertTrue(Cue.LEAVE !in cues)

        advanceTimeBy(10_000L)
        result.complete(false)
        runCurrent()
        assertEquals(CrashAlertState.SosUnconfirmed, controller.state.value)
        advanceTimeBy(49_999L)
        runCurrent()
        controller.startCountdown()
        assertEquals(CrashAlertState.Idle, controller.state.value)

        advanceTimeBy(1L)
        controller.startCountdown()
        assertEquals(CrashAlertState.Countdown(15), controller.state.value)
    }

    @Test
    fun cancellationDuringSenderPreparationDeniesCommit() = runTest {
        val preparationStarted = CompletableDeferred<Unit>()
        val finishPreparation = CompletableDeferred<Unit>()
        var dispatched = false
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = error("Expected guarded send")

                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit,
                ): SmsSendResult =
                    withContext(NonCancellable) {
                        preparationStarted.complete(Unit)
                        finishPreparation.await()
                        dispatched = tryCommit()
                        if (dispatched) SmsSendResult.SENT else SmsSendResult.FAILED
                    }
            },
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue(preparationStarted.isCompleted)

        assertTrue(controller.cancelShown())
        finishPreparation.complete(Unit)
        runCurrent()

        assertEquals(false, dispatched)
        assertEquals(CrashAlertState.Idle, controller.state.value)
        controller.startCountdown()
        assertEquals(CrashAlertState.Countdown(15), controller.state.value)
    }

    @Test
    fun expiresOnTheFirstTickAfterSleepingPastTheDeadline() = runTest {
        val sms = RecordingSmsSender()
        var sleepMillis = 0L
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime + sleepMillis },
            currentSettings = { settings },
        )
        controller.startCountdown()
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(CrashAlertState.Countdown(11), controller.state.value)

        sleepMillis = 12_000
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, sms.sent.size)
        assertEquals(CrashAlertState.SosSent(), controller.state.value)
    }

    @Test
    fun cancellingAfterTheClockJumpsPreventsSending() = runTest {
        val sms = RecordingSmsSender()
        var sleepMillis = 0L
        var held = false
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime + sleepMillis },
            currentSettings = { settings },
            holdAwake = { timeout ->
                assertEquals(15_000L + SmsSender.GUARDED_RESULT_TIMEOUT_MILLIS + 5_000L, timeout)
                held = true
                AutoCloseable { held = false }
            },
        )
        controller.startCountdown()
        advanceTimeBy(4_000)
        runCurrent()
        assertTrue(held)
        sleepMillis = 12_000
        assertTrue(controller.cancelShown())
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(CrashAlertState.Idle, controller.state.value)
        assertEquals(0, sms.sent.size)
        assertFalse(held)
    }

    @Test
    fun wakeLockIsHeldThroughDispatchAndReleasedAfterSuccess() = runTest {
        var held = false
        var heldDuringSend = false
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    heldDuringSend = held
                    return true
                }
            },
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            holdAwake = {
                held = true
                AutoCloseable { held = false }
            },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()

        assertTrue(heldDuringSend)
        assertEquals(CrashAlertState.SosSent(), controller.state.value)
        assertFalse(held)
    }

    @Test
    fun aSenderThatThrowsIsNotAnUncaughtErrorAndReleasesTheWakeLock() = runTest {
        var held = false
        var heldDuringSend = false
        val failure = IllegalStateException("SMS stack crashed")
        var uncaught: Throwable? = null
        val processScope = CoroutineScope(
            StandardTestDispatcher(testScheduler) + SupervisorJob() +
                CoroutineExceptionHandler { _, error -> uncaught = error }
        )
        val controller = CrashAlertController(
            alertScope = processScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    heldDuringSend = held
                    throw failure
                }
            },
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            holdAwake = {
                held = true
                AutoCloseable { held = false }
            },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()

        assertTrue(heldDuringSend)
        assertEquals("The process scope has nobody to report to", null, uncaught)
        assertFalse(held)
        assertEquals(CrashAlertState.SosUnconfirmed, controller.state.value)
    }

    @Test
    fun simulationNeverTakesTheWakeLock() = runTest {
        var acquisitions = 0
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = RecordingSmsSender(),
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            holdAwake = {
                acquisitions++
                null
            },
        )
        controller.startCountdown(isSimulation = true)
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(CrashAlertState.SosSent(isSimulation = true), controller.state.value)
        assertEquals(0, acquisitions)
    }

    @Test
    fun wakeLockFailureStillDispatchesSos() = runTest {
        val sms = RecordingSmsSender()
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            holdAwake = { throw SecurityException("WAKE_LOCK denied") },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(listOf(settings.emergencyContactPhone), sms.sent)
        assertEquals(CrashAlertState.SosSent(), controller.state.value)
    }

    @Test
    fun cancellationWhileTakingTheWakeLockStopsTheCountdown() = runTest {
        val sms = RecordingSmsSender()
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settings },
            holdAwake = { throw CancellationException("Session closed") },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()

        assertEquals(emptyList<String>(), sms.sent)
        assertEquals(CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun deepSleepCountsTowardSosCooldown() = runTest {
        val sms = RecordingSmsSender()
        var sleepMillis = 0L
        val controller = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = silentCues,
            clockMillis = { testScheduler.currentTime + sleepMillis },
            currentSettings = { settings },
        )
        controller.startCountdown()
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(1, sms.sent.size)

        advanceTimeBy(CrashAlertController.DEFAULT_RESULT_DISPLAY_MILLIS)
        runCurrent()
        val awakeTime = testScheduler.currentTime
        sleepMillis += 59_999L - CrashAlertController.DEFAULT_RESULT_DISPLAY_MILLIS
        controller.startCountdown()
        assertEquals(CrashAlertState.Idle, controller.state.value)
        assertEquals(1, sms.sent.size)

        sleepMillis += 1L
        assertEquals(awakeTime, testScheduler.currentTime)
        controller.startCountdown()
        assertEquals(CrashAlertState.Countdown(15), controller.state.value)
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(2, sms.sent.size)
    }
}
