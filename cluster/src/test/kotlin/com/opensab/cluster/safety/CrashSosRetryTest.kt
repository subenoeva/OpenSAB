package com.opensab.cluster.safety

import com.opensab.cluster.cancelShown
import com.opensab.cluster.text.englishReadyText
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSendResult.FAILED
import com.opensab.domain.message.SmsSendResult.SENT
import com.opensab.domain.message.SmsSendResult.UNCERTAIN
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.IconId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A crash with no coverage: the phone keeps trying, but never sends twice what may have arrived. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashSosRetryTest {

    /** Answers [results] in order and then the last one for ever. */
    private class ScriptedSender(private vararg val results: SmsSendResult) : SmsSender {
        var attempts = 0
        var commitFirst = true
        val texts = mutableListOf<String>()
        val numbers = mutableListOf<String>()
        override suspend fun send(recipientNumber: String, text: String) = error("Expected the guarded send")
        override suspend fun send(
            recipientNumber: String,
            text: String,
            tryCommit: () -> Boolean,
            onDispatchRejected: () -> Unit,
        ): SmsSendResult {
            if (commitFirst && !tryCommit()) return FAILED
            texts += text
            numbers += recipientNumber
            return results[minOf(attempts++, results.lastIndex)]
        }
    }

    private class Rig(test: TestScope, val sender: SmsSender) {
        val cues = MockCuePlayer()
        var awake = 0
        var position: Pair<Double, Double>? = null
        var phone = "+34600111222"
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = sender,
            cuePlayer = cues,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(true, "Ana", phone, 15) },
            lastKnownPosition = { position },
            holdAwake = {
                awake++
                AutoCloseable { awake-- }
            },
        )
        val state get() = controller.state.value
    }

    private fun TestScope.expireCountdown(rig: Rig) {
        rig.controller.startCountdown()
        advanceTimeBy(15_000)
        runCurrent()
    }

    @Test
    fun aDefiniteFailureIsRetriedUntilTheSmsLeaves() = runTest {
        val sender = ScriptedSender(FAILED, FAILED, SENT)
        val rig = Rig(this, sender)
        expireCountdown(rig)
        assertEquals(CrashAlertState.SosRetryPending, rig.state)
        assertTrue("Asleep there would be no retry", rig.awake > 0)

        rig.position = 42.0 to -8.0
        advanceTimeBy(CrashAlertController.SOS_RETRY_WAITS_MILLIS.take(2).sum())
        runCurrent()

        assertEquals(3, sender.attempts)
        assertEquals(CrashAlertState.SosSent(), rig.state)
        assertTrue("Each attempt looks for the position again", sender.texts.last().contains("mlat=42.0"))
        advanceTimeBy(3_600_000)
        assertEquals("Sent once is sent", 3, sender.attempts)
        assertEquals(0, rig.awake)
    }

    @Test
    fun aNumberChangedDuringAnAlertIsForTheNextOne() = runTest {
        val sender = ScriptedSender(FAILED, FAILED, SENT)
        val rig = Rig(this, sender)
        rig.controller.startCountdown()
        rig.phone = "+34600333444"
        advanceTimeBy(3_600_000)
        assertEquals(List(3) { "+34600111222" }, sender.numbers)
    }

    @Test
    fun retriesGrowApartAndGiveUpBetweenTenAndFifteenMinutes() = runTest {
        val waits = CrashAlertController.SOS_RETRY_WAITS_MILLIS
        assertEquals(waits.sorted(), waits)
        assertTrue(waits.sum() in 600_000L..900_000L)
        val sender = ScriptedSender(FAILED)
        val rig = Rig(this, sender)
        expireCountdown(rig)

        advanceTimeBy(waits.sum())
        runCurrent()

        assertEquals(waits.size + 1, sender.attempts)
        assertEquals(CrashAlertState.SosFailed, rig.state)
        advanceTimeBy(3_600_000)
        assertEquals(waits.size + 1, sender.attempts)
        assertEquals(CrashAlertState.Idle, rig.state)
        assertEquals(0, rig.awake)
    }

    @Test
    fun anUncertainResultIsNeverRetried() = runTest {
        val sender = ScriptedSender(UNCERTAIN)
        val rig = Rig(this, sender)
        expireCountdown(rig)
        assertEquals(CrashAlertState.SosUnconfirmed, rig.state)

        advanceTimeBy(3_600_000)

        assertEquals(1, sender.attempts)
        assertEquals(CrashAlertState.Idle, rig.state)
    }

    @Test
    fun anUncertainRetryEndsTheRetries() = runTest {
        val sender = ScriptedSender(FAILED, UNCERTAIN)
        val rig = Rig(this, sender)
        expireCountdown(rig)
        advanceTimeBy(3_600_000)

        assertEquals(2, sender.attempts)
    }

    @Test
    fun aFailureBeforeTheCommitmentIsRetriedToo() = runTest {
        val sender = ScriptedSender(FAILED, SENT).apply { commitFirst = false }
        val rig = Rig(this, sender)
        expireCountdown(rig)
        assertEquals(CrashAlertState.SosRetryPending, rig.state)
    }

    @Test
    fun theWaitIsCancelledFromTheHandlebarAndFromThePhone() = runTest {
        val sender = ScriptedSender(FAILED)
        val rig = Rig(this, sender)
        val page = CrashCountdownPageProvider(rig.controller, englishReadyText)
        expireCountdown(rig)
        assertEquals(IconId.LIVE_CANCEL_ONE_BUTTON, page.render(1).leftActionContentIconId)
        assertTrue(rig.controller.takePress(HandlebarEvent.ButtonPressed(FunctionId.SELECT)))
        assertEquals(CrashAlertState.Idle, rig.state)

        advanceTimeBy(60_000)
        expireCountdown(rig)
        rig.cues.reset()
        assertTrue(rig.controller.cancelShown())
        assertEquals(listOf(Cue.LEAVE), rig.cues.played)
        advanceTimeBy(3_600_000)
        runCurrent()
        assertEquals(2, sender.attempts)
        assertEquals(0, rig.awake)
    }

    @Test
    fun aSecondImpactWhileRetryingDoesNotStartAnotherAlert() = runTest {
        val rig = Rig(this, ScriptedSender(FAILED))
        expireCountdown(rig)

        rig.controller.startCountdown()
        rig.controller.startCountdown(isSimulation = true)

        assertEquals(CrashAlertState.SosRetryPending, rig.state)
        assertTrue(rig.state.isRealAlertActive())
        assertFalse(rig.controller.cancelShown(simulationOnly = true))
    }

    @Test
    fun aSenderThatBreaksAfterTheCommitmentIsUncertain() = runTest {
        var attempts = 0
        val rig = Rig(this, object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String): Boolean {
                attempts++
                error("SMS stack crashed")
            }
        })
        expireCountdown(rig)

        assertEquals(CrashAlertState.SosUnconfirmed, rig.state)
        advanceTimeBy(3_600_000)
        assertEquals(1, attempts)
    }
}
