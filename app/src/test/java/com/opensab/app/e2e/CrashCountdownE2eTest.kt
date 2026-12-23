package com.opensab.app.e2e

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashCountdownE2eTest {
    @Test
    fun sendsOneCountdownFrameAtMountAndPerTick() = runTest {
        val harness = SessionHarness(backgroundScope, crashClockMillis = { testScheduler.currentTime })
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        val total = CrashAlertSettings.DEFAULT_COUNTDOWN_SECONDS
        var observed = harness.btu.baseFrames().size
        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        val initial = harness.btu.baseFrames().drop(observed).single()
        assertTrue(initial.payload.containsAscii("SOS"))
        assertTrue(initial.payload.containsAscii("${total}s"))

        harness.btu.projectionReceiptDelayMs = 20
        val countdownStarted = testScheduler.currentTime
        for (seconds in total - 1 downTo 1) {
            observed = harness.btu.baseFrames().size
            val checkAt = countdownStarted + (total - seconds) * 1_000L + 50
            advanceTimeBy(checkAt - testScheduler.currentTime)
            runCurrent()
            val frames = harness.btu.baseFrames().drop(observed)
            assertEquals("Frame count at ${seconds}s", 1, frames.size)
            assertTrue("Frame contents at ${seconds}s", frames.single().payload.containsAscii("${seconds}s"))
        }

        observed = harness.btu.baseFrames().size
        advanceTimeBy(1_000)
        runCurrent()
        val result = harness.btu.baseFrames().drop(observed).single()
        assertTrue(result.payload.containsAscii("SOS Sent"))
        assertTrue(result.payload.containsAscii("Test"))
    }

    @Test
    fun `the alert reaches the cluster in the language of the rider, and the next page follows a change`() = runTest {
        var spanish = true
        val harness = SessionHarness(
            backgroundScope,
            crashClockMillis = { testScheduler.currentTime },
            clusterResolver = ClusterTextResolver { if (spanish && it == ClusterToken.CRASH_CANCEL) "Cancela" else englishClusterText.resolve(it) },
        )
        harness.connect().getOrThrow()
        harness.handOverScreen()

        harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Cancela"))

        spanish = false
        advanceTimeBy(1_050)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Crash? Cancel"))
    }
}
