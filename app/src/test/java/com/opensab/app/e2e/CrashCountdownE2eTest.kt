package com.opensab.app.e2e

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CrashCountdownE2eTest {
    @Test
    fun sendsOneCountdownFrameAtMountAndPerTick() = runTest {
        val harness = SessionHarness(backgroundScope, crashClockMillis = { testScheduler.currentTime })
        harness.connect().getOrThrow()
        harness.handOverScreen()
        // At rest: an alert right behind the root menu is written twice, which is another test.
        advanceTimeBy(1_000)
        runCurrent()

        val total = CrashAlertSettings.DEFAULT_COUNTDOWN_SECONDS
        var observed = harness.btu.baseFrames().size
        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        val initial = harness.btu.baseFrames().drop(observed).single()
        assertTrue(initial.payload.containsAscii("SOS"))
        assertTrue(initial.payload.containsAscii("Cancel? ${total} s"))

        harness.btu.projectionReceiptDelayMs = 20
        val countdownStarted = testScheduler.currentTime
        for (seconds in total - 1 downTo 1) {
            observed = harness.btu.baseFrames().size
            val checkAt = countdownStarted + (total - seconds) * 1_000L + 50
            advanceTimeBy(checkAt - testScheduler.currentTime)
            runCurrent()
            val frames = harness.btu.baseFrames().drop(observed)
            assertEquals("Frame count at ${seconds}s", 1, frames.size)
            assertTrue("Frame contents at ${seconds}s", frames.single().payload.containsAscii("Cancel? ${seconds} s"))
        }

        observed = harness.btu.baseFrames().size
        advanceTimeBy(1_000)
        runCurrent()
        val result = harness.btu.baseFrames().drop(observed).single()
        assertTrue(result.payload.containsAscii("SOS Sent"))
        assertTrue(result.payload.containsAscii("Test"))
    }

    @Test
    fun `the alert reaches the cluster in the language of the rider, and a change of language draws it again`() = runTest {
        var spanish = true
        val harness = SessionHarness(
            backgroundScope,
            crashClockMillis = { testScheduler.currentTime },
            clusterResolver = ClusterTextResolver { if (spanish && it == ClusterToken.CRASH_CANCEL) "Cancela?" else englishClusterText.resolve(it) },
        )
        harness.connect().getOrThrow()
        harness.handOverScreen()

        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Cancela?"))

        spanish = false
        harness.readyText.refresh()
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Cancel? "))
    }

    @Test
    fun `an alert that is over is not drawn again, and the menu goes out at once`() = runTest {
        val harness = ridingWithADashThatSkips()
        harness.crashAlertController.startCountdown(isSimulation = true)
        advanceTimeBy(1_030)
        runCurrent()

        val before = harness.btu.baseFrames().size
        harness.btu.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(CrashAlertState.Idle, harness.crashAlertController.state.value)
        val after = harness.btu.baseFrames().drop(before)
        assertEquals("one page, and not the alert", listOf(false), after.map { it.payload.containsAscii("SOS") })
    }

    @Test
    fun `a cancelled alert leaves the dash, even cancelled right after the countdown moved`() = runTest {
        val harness = ridingWithADashThatSkips()
        harness.crashAlertController.startCountdown(isSimulation = true)
        advanceTimeBy(2_020)
        runCurrent()
        assertTrue(harness.btu.painted!!.payload.containsAscii("SOS"))

        harness.btu.press(FunctionId.SELECT)
        advanceTimeBy(500)
        runCurrent()

        assertFalse("the rider still reads the alert", harness.btu.painted!!.payload.containsAscii("SOS"))
        val settled = harness.btu.baseFrames().size
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("a dash at rest is left alone", settled, harness.btu.baseFrames().size)
    }

    @Test
    fun `an alert that ends by itself leaves the dash`() = runTest {
        val harness = ridingWithADashThatSkips()
        harness.crashAlertController.startCountdown(isSimulation = true)
        advanceTimeBy(120_000)
        runCurrent()

        assertEquals(CrashAlertState.Idle, harness.crashAlertController.state.value)
        assertFalse("the rider still reads the alert", harness.btu.painted!!.payload.containsAscii("SOS"))
    }

    @Test
    fun `an alert raised right after another page goes out at once and is painted`() = runTest {
        val harness = ridingWithADashThatSkips()
        harness.btu.press(FunctionId.NEXT)
        advanceTimeBy(40)
        runCurrent()

        val before = harness.btu.baseFrames().size
        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue("written without waiting", harness.btu.baseFrames().drop(before).single().payload.containsAscii("SOS"))

        advanceTimeBy(500)
        runCurrent()
        assertTrue("the rider reads the alert", harness.btu.painted!!.payload.containsAscii("SOS"))
    }

    @Test
    fun `an alert whose words fail in any way goes up in English`() = runTest {
        val harness = ridingWithADashThatSkips(
            ClusterTextResolver { if (it.name.startsWith("CRASH_")) throw IOException("no words") else englishClusterText.resolve(it) }
        )
        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Cancel? "))
    }

    /** Connected, on the root menu and at rest, on a dash that does not paint pages in a rush. */
    private suspend fun TestScope.ridingWithADashThatSkips(words: ClusterTextResolver = englishClusterText): SessionHarness {
        val harness = SessionHarness(
            backgroundScope,
            crashClockMillis = { testScheduler.currentTime },
            clusterResolver = words,
        )
        harness.btu.clockMillis = { testScheduler.currentTime }
        harness.btu.unpaintedWithinMs = 200
        harness.btu.projectionReceiptDelayMs = 20
        harness.connect().getOrThrow()
        harness.handOverScreen()
        advanceTimeBy(2_000)
        runCurrent()
        return harness
    }
}
