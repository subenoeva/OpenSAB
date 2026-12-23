package com.opensab.cluster.safety

import com.opensab.cluster.cancelShown
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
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

    private class Rig(
        test: TestScope,
        var result: SmsSendResult = SmsSendResult.SENT,
        phone: String = "+34600111222",
    ) {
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
            currentSettings = { CrashAlertSettings(true, "Ana", phone, 15) },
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
        assertTrue(rig.controller.cancelShown())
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
        rig.controller.cancelShown()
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
        rig.controller.cancelShown()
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

    /** An observer that runs inside the emission sees the alert before whoever started it returns. */
    private fun cancellingInsideTheEmission(observed: (CrashAlertController) -> Flow<*>, wanted: (CrashAlertState) -> Boolean) =
        runTest {
            val rig = Rig(this)
            var cancelled = false
            val observer = backgroundScope.launch(Dispatchers.Unconfined) {
                observed(rig.controller).collect {
                    val shown = rig.controller.alert.value
                    if (wanted(shown.state)) cancelled = rig.controller.cancelIfCurrent(shown.runId!!)
                }
            }
            rig.controller.startCountdown()
            advanceTimeBy(5_000)
            runCurrent()

            assertTrue(cancelled)
            assertEquals(AlertSnapshot.NONE, rig.controller.alert.value)
            assertEquals(CrashAlertState.Idle, rig.state)

            observer.cancel()
            advanceTimeBy(60_000)
            rig.controller.startCountdown()
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals("Only the alert nobody cancelled", 1, rig.sent)
        }

    @Test
    fun cancellingAsTheAlertIsPublishedLeavesNothingBehind() =
        cancellingInsideTheEmission({ it.alert }, { it is CrashAlertState.Countdown })

    @Test
    fun cancellingAsItsStateIsPublishedLeavesNothingBehind() =
        cancellingInsideTheEmission({ it.state }, { it is CrashAlertState.Countdown })

    @Test
    fun cancellingAsASecondIsPublishedLeavesNothingBehind() =
        cancellingInsideTheEmission({ it.alert }, { it == CrashAlertState.Countdown(13) })

    @Test
    fun anAlertStartedAsAnotherIsCancelledIsNotCutShort() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        val cancel = rig.cancelShownNow()
        val observer = backgroundScope.launch(Dispatchers.Unconfined) {
            rig.controller.alert.drop(1).first { it.state is CrashAlertState.Idle }
            rig.controller.startCountdown()
        }
        assertTrue(cancel())
        observer.join()

        assertEquals(CrashAlertState.Countdown(15), rig.state)
        assertEquals(rig.state, rig.controller.alert.value.state)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(1, rig.sent)
    }

    @Test
    fun aPhoneThatCannotBeDialledIsAFailureAndNotAnSms() = runTest {
        val rig = Rig(this, phone = "+")
        rig.controller.startCountdown()
        advanceTimeBy(15_000)
        runCurrent()

        assertEquals(CrashAlertState.SosFailed, rig.state)
        assertEquals(0, rig.sent)
    }

    private val outcomes = mapOf(
        SmsSendResult.SENT to CrashAlertState.SosSent(),
        SmsSendResult.UNCERTAIN to CrashAlertState.SosUnconfirmed,
    )

    @Test
    fun theOutcomeCanBeDismissedOnceItIsAllOver() = runTest {
        for ((result, outcome) in outcomes) {
            val rig = Rig(this, result)
            rig.controller.startCountdown()
            advanceTimeBy(15_001)
            runCurrent()
            assertEquals(outcome, rig.state)
            val shown = rig.controller.alert.value.runId!!
            assertFalse("It is not a cancel", rig.controller.cancelIfCurrent(shown))

            assertTrue(rig.controller.dismissIfCurrent(shown))

            assertEquals(CrashAlertState.Idle, rig.state)
            assertEquals(1, rig.sent)
        }
    }

    @Test
    fun aFailureForGoodCanBeDismissed() = runTest {
        val rig = Rig(this, phone = "")
        rig.controller.startCountdown()
        advanceTimeBy(15_001)
        runCurrent()
        assertEquals(CrashAlertState.SosFailed, rig.state)

        assertTrue(rig.controller.dismissIfCurrent(rig.controller.alert.value.runId!!))

        assertEquals(CrashAlertState.Idle, rig.state)
    }

    @Test
    fun dismissingNeverCancels() = runTest {
        val rig = Rig(this, SmsSendResult.FAILED)
        var whileSending: Boolean? = null
        rig.afterCommit = { whileSending = rig.controller.dismissIfCurrent(rig.controller.alert.value.runId!!) }
        rig.controller.startCountdown()
        runCurrent()
        val run = rig.controller.alert.value.runId!!

        assertFalse("Counting down", rig.controller.dismissIfCurrent(run))
        advanceTimeBy(15_001)
        runCurrent()
        assertEquals("Sending", false, whileSending)
        assertEquals(CrashAlertState.SosRetryPending, rig.state)
        assertFalse("Waiting to try again", rig.controller.dismissIfCurrent(run))
        assertEquals(CrashAlertState.SosRetryPending, rig.state)
    }

    /** A dismissal drawn for the outcome of a test, when a real alert has already taken its place. */
    @Test
    fun aLateDismissDoesNotTouchTheNextAlert() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        advanceTimeBy(15_001)
        runCurrent()
        val old = rig.controller.alert.value.runId!!
        rig.controller.startCountdown()
        runCurrent()

        assertFalse(rig.controller.dismissIfCurrent(old))

        assertEquals(CrashAlertState.Countdown(15), rig.state)
        advanceTimeBy(15_001)
        runCurrent()
        assertFalse(rig.controller.dismissIfCurrent(old))
        assertEquals(CrashAlertState.SosSent(), rig.state)
        assertEquals(1, rig.sent)
    }

    @Test
    fun dismissingTheOutcomeKeepsTheCooldown() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        advanceTimeBy(15_001)
        runCurrent()
        rig.controller.dismissIfCurrent(rig.controller.alert.value.runId!!)

        rig.controller.startCountdown()
        advanceTimeBy(15_001)
        runCurrent()

        assertEquals(1, rig.sent)
    }

    @Test
    fun theMirrorOffersToDismissOnlyWhatIsOver() = runTest {
        val rig = Rig(this)
        val page = CrashCountdownPageProvider(rig.controller, englishClusterText)
        rig.afterCommit = { assertFalse(page.mirror().actions.single().enabled) }
        rig.controller.startCountdown()
        runCurrent()
        assertEquals(MirrorPurpose.CancelCrash, page.mirror().actions.single().purpose)

        advanceTimeBy(15_001)
        runCurrent()

        val action = page.mirror().actions.single()
        assertEquals(MirrorPurpose.DismissCrash, action.purpose)
        assertTrue(action.enabled)
    }
}
