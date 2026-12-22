package com.opensab.cluster.safety

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Cancel belongs to the alert it was drawn for, however late the press arrives. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashCancelIdentityTest {

    private class Rig(test: TestScope, var result: SmsSendResult = SmsSendResult.SENT) {
        var sent = 0
        var beforeCommit: () -> Unit = {}
        var afterCommit: () -> Unit = {}
        val cues = MockCuePlayer()
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = error("Expected the guarded send")
                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit,
                ): SmsSendResult {
                    beforeCommit()
                    if (!tryCommit()) return SmsSendResult.FAILED
                    sent++
                    afterCommit()
                    return result
                }
            },
            cuePlayer = cues,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(true, "Ana", "+34600111222", 15) },
        )
        val state get() = controller.state.value

        /** What the notification's Cancel does, taken from the alert on show right now. */
        fun cancelShownNow(): () -> Boolean {
            val shown = controller.alert.value
            return { controller.cancelIfCurrent(shown.runId!!, simulationOnly = shown.state.isSimulationState()) }
        }
    }

    @Test
    fun theCancelOfAnEarlierAlertDoesNotReachTheNextOne() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        val old = rig.cancelShownNow()
        assertTrue(rig.controller.cancel())
        rig.controller.startCountdown()
        runCurrent()

        assertFalse(old())

        assertEquals(CrashAlertState.Countdown(15), rig.state)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(1, rig.sent)
    }

    @Test
    fun theCancelOfAnEarlierTestDoesNotReachTheNextTest() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        val old = rig.cancelShownNow()
        rig.controller.cancel()
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()

        assertFalse(old())

        assertEquals(CrashAlertState.Countdown(15, isSimulation = true), rig.state)
    }

    @Test
    fun theCancelOfATestDoesNotReachTheRealAlertThatReplacedIt() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        val old = rig.cancelShownNow()
        rig.controller.startCountdown()
        runCurrent()

        assertFalse(old())

        assertEquals(CrashAlertState.Countdown(15), rig.state)
    }

    @Test
    fun aSecondPressDoesNothing() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        val cancel = rig.cancelShownNow()
        rig.cues.reset()

        assertTrue(cancel())
        assertFalse(cancel())

        assertEquals(listOf(Cue.LEAVE), rig.cues.played)
        advanceTimeBy(3_600_000)
        assertEquals(0, rig.sent)
    }

    @Test
    fun theSameCancelStillWorksAfterTicksAndWhileWaitingToRetry() = runTest {
        val rig = Rig(this, SmsSendResult.FAILED)
        rig.controller.startCountdown()
        runCurrent()
        val cancel = rig.cancelShownNow()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(CrashAlertState.SosRetryPending, rig.state)

        assertTrue(cancel())

        advanceTimeBy(3_600_000)
        assertEquals(1, rig.sent)
    }

    @Test
    fun aCancelJustBeforeTheCommitmentStopsTheSms() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        val cancel = rig.cancelShownNow()
        var accepted: Boolean? = null
        rig.beforeCommit = { accepted = cancel() }
        advanceTimeBy(15_000)
        runCurrent()

        assertEquals(true, accepted)
        assertEquals(0, rig.sent)
        assertEquals(CrashAlertState.Idle, rig.state)
    }

    @Test
    fun aCancelJustAfterTheCommitmentIsRefused() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        val cancel = rig.cancelShownNow()
        var accepted: Boolean? = null
        rig.afterCommit = { accepted = cancel() }
        advanceTimeBy(15_000)
        runCurrent()

        assertEquals(false, accepted)
        assertEquals(CrashAlertState.SosSent(), rig.state)
    }

    @Test
    fun anOutcomeIsNotSomethingToCancel() = runTest {
        for (result in listOf(SmsSendResult.SENT, SmsSendResult.UNCERTAIN)) {
            val rig = Rig(this, result)
            rig.controller.startCountdown()
            runCurrent()
            val cancel = rig.cancelShownNow()
            advanceTimeBy(15_000)
            runCurrent()
            val outcome = rig.state

            assertFalse("$result", cancel())
            assertEquals(outcome, rig.state)
        }
    }

    @Test
    fun aRealAlertRefusesAnOrderForTestsOnly() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        assertFalse(rig.controller.cancelIfCurrent(rig.controller.alert.value.runId!!, simulationOnly = true))
        assertEquals(CrashAlertState.Countdown(15), rig.state)
    }

    @Test
    fun aRunKeepsItsIdentityThroughRetriesAndNoOtherRunHasIt() = runTest {
        val rig = Rig(this, SmsSendResult.FAILED)
        val seen = mutableListOf<AlertSnapshot>()
        backgroundScope.launch { rig.controller.alert.collect { seen += it } }
        runCurrent()
        rig.controller.startCountdown()
        advanceTimeBy(30_000)
        runCurrent()
        rig.controller.cancel()
        runCurrent()
        val first = seen.mapNotNull { it.runId }.distinct().single()
        assertTrue(seen.any { it.state == CrashAlertState.SosRetryPending })
        assertEquals(AlertSnapshot.NONE, seen.first())
        assertEquals(AlertSnapshot.NONE, seen.last())

        rig.controller.startCountdown(isSimulation = true)
        assertNotEquals(first, rig.controller.alert.value.runId)

        val elsewhere = Rig(this)
        elsewhere.controller.startCountdown()
        assertNotEquals("Nor in another process", first, elsewhere.controller.alert.value.runId)
    }
}
