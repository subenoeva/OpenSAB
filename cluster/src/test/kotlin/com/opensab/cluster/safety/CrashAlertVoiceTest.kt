package com.opensab.cluster.safety

import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.speech.SpeechSynthesizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** What the rider hears of a crash alert, against the real controller and a voice that takes its time. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertVoiceTest {

    /** Starts [latency] after being asked, takes as long as [lasts] says, and notes when it was heard. */
    private class Voice(private val test: TestScope) : SpeechSynthesizer {
        class Heard(val at: Long, val text: String) {
            var until: Long? = null
            var whole = false
        }

        val heard = mutableListOf<Heard>()
        var asked = 0
        var latency: (text: String) -> Long = { 200 }
        var lasts: (text: String) -> Long = { if ("cancel" in it) 4_500 else 1_300 }
        var speaks: suspend () -> Boolean = { true }
        val texts get() = heard.map { it.text }

        override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean {
            asked++
            if (!speaks()) return false
            delay(latency(text))
            onStart()
            val phrase = Heard(test.testScheduler.currentTime, text).also(heard::add)
            try {
                delay(lasts(text))
                phrase.whole = true
            } finally {
                phrase.until = test.testScheduler.currentTime
            }
            return true
        }

        override fun stop() = Unit
    }

    private class Sender(private vararg val results: SmsSendResult) : SmsSender {
        var attempts = 0
        override suspend fun send(recipientNumber: String, text: String) = error("Expected the guarded send")
        override suspend fun send(
            recipientNumber: String,
            text: String,
            tryCommit: () -> Boolean,
            onDispatchRejected: () -> Unit,
        ): SmsSendResult {
            if (!tryCommit()) return SmsSendResult.FAILED
            delay(1_000)
            return results[minOf(attempts++, results.lastIndex)]
        }
    }

    private class Rig(test: TestScope, val seconds: Int = 15, vararg results: SmsSendResult = arrayOf(SmsSendResult.SENT)) {
        val sender = Sender(*results)
        val voice = Voice(test)
        val focus = RecordingAudioFocus()
        val cues = MockCuePlayer()
        var linked = true
        var hushed = 0
        var rests = 0
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = sender,
            cuePlayer = cues,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(true, "Ana", "+34600111222", seconds) },
        )

        init {
            CrashAlertVoice(
                alert = controller.alert,
                handlebarHeard = { linked },
                words = ::text,
                synthesizer = voice,
                audioFocus = focus,
                hushOthers = { hushed++ },
                rest = { rests++ },
                scope = test.backgroundScope,
            ).start()
            test.runCurrent()
        }

        private fun text(phrase: CrashPhrase) = when (phrase) {
            is CrashPhrase.Started ->
                "crash, cancel with ${if (phrase.handlebarHeard) "any button" else "the phone"}" + if (phrase.isSimulation) ", test" else ""
            is CrashPhrase.SecondsLeft -> "${phrase.seconds} left"
            else -> phrase.toString()
        }
    }

    private fun TestScope.after(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun itSaysWhatHappensThenTheTimeAndHowItEnded() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(20_000)
        assertEquals(listOf("crash, cancel with any button", "10 left", "5 left", "Sent"), rig.voice.texts)
        assertTrue(rig.voice.heard.all { it.whole })
    }

    /** A number is only true while the alert shows it. */
    @Test
    fun theSecondsAreTrueWhenTheyAreHeard() = runTest {
        for (seconds in 15..60) for (intro in listOf(2_000L, 4_500L, 6_300L)) for (latency in listOf(50L, 400L)) {
            val rig = Rig(this, seconds)
            rig.voice.lasts = { if ("cancel" in it) intro else 1_300 }
            rig.voice.latency = { latency }
            val started = testScheduler.currentTime
            rig.controller.startCountdown()
            after(seconds * 1_000L + 10_000)
            val said = rig.voice.heard.filter { "left" in it.text }
            assertTrue("$seconds s: ${rig.voice.texts}", "5 left" in said.map { it.text })
            assertTrue("$seconds s: ${rig.voice.texts}", said.size in 1..3)
            for (phrase in said) {
                val left = started + seconds * 1_000L - phrase.at
                val number = phrase.text.substringBefore(" ").toInt()
                assertTrue("$number said with $left ms left", left in (number - 1) * 1_000L + 1..number * 1_000L)
            }
        }
    }

    @Test
    fun anEngineThatIsLateDoesNotSayASecondThatIsGone() = runTest {
        val rig = Rig(this)
        rig.voice.latency = { if ("left" in it) 1_500 else 200 }
        rig.controller.startCountdown()
        after(15_000)
        assertEquals(listOf("crash, cancel with any button"), rig.voice.texts)
    }

    /** The last three beeps are left alone. */
    @Test
    fun nothingIsBeingSaidInTheLastThreeSeconds() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(15_000)
        assertTrue(rig.voice.heard.all { it.until!! <= 12_000 })
    }

    @Test
    fun withoutTheHandlebarItAsksForThePhone() = runTest {
        val rig = Rig(this)
        rig.linked = false
        rig.controller.startCountdown()
        after(1_000)
        assertEquals(listOf("crash, cancel with the phone"), rig.voice.texts)
    }

    @Test
    fun cancellingCutsThePhraseAtOnceAndSaysSo() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(2_000)
        assertTrue(rig.controller.cancelIfCurrent(rig.controller.alert.value.runId!!))
        after(5_000)
        assertEquals(listOf("crash, cancel with any button", "Cancelled"), rig.voice.texts)
        assertEquals(2_000L, rig.voice.heard.first().until)
        assertEquals(0, rig.sender.attempts)
    }

    /** By then it cannot be cancelled any more. */
    @Test
    fun howToCancelIsCutWhenTheSmsIsOnItsWay() = runTest {
        val rig = Rig(this)
        rig.voice.lasts = { if ("cancel" in it) 60_000 else 1_300 }
        rig.controller.startCountdown()
        after(20_000)
        assertEquals(15_000L, rig.voice.heard.first().until)
        assertEquals("Sent", rig.voice.texts.last())
    }

    @Test
    fun aTestSaysItIsOneHoweverItEnds() = runTest {
        val finished = Rig(this)
        finished.controller.startCountdown(isSimulation = true)
        after(20_000)
        assertEquals("crash, cancel with any button, test", finished.voice.texts.first())
        assertEquals("TestOver", finished.voice.texts.last())
        assertEquals(1, finished.voice.texts.count { it == "TestOver" })

        val cancelled = Rig(this)
        cancelled.controller.startCountdown(isSimulation = true)
        after(1_000)
        cancelled.controller.cancelIfCurrent(cancelled.controller.alert.value.runId!!)
        after(5_000)
        assertEquals("TestOver", cancelled.voice.texts.last())
        assertEquals(0, finished.sender.attempts + cancelled.sender.attempts)
    }

    @Test
    fun aFailedSmsSaysThatThereWillBeAnotherTry() = runTest {
        val rig = Rig(this, 15, SmsSendResult.FAILED, SmsSendResult.SENT)
        rig.controller.startCountdown()
        after(45_000)
        assertEquals(listOf("WillRetry", "Sent"), rig.voice.texts.takeLast(2))
    }

    @Test
    fun withNoTriesLeftItSaysItWasNotSent() = runTest {
        val rig = Rig(this, 15, SmsSendResult.FAILED)
        rig.controller.startCountdown()
        after(CrashAlertController.SOS_RETRY_WINDOW_MILLIS + 60_000)
        assertEquals("NotSent", rig.voice.texts.last())
        assertEquals(1, rig.voice.texts.count { it == "NotSent" })
    }

    @Test
    fun anSmsNobodyCanConfirmIsNotSaidToBeSent() = runTest {
        val rig = Rig(this, 15, SmsSendResult.UNCERTAIN)
        rig.controller.startCountdown()
        after(30_000)
        assertEquals("Unconfirmed", rig.voice.texts.last())
        assertFalse("Sent" in rig.voice.texts)
    }

    /** Putting an outcome away is not cancelling anything. */
    @Test
    fun closingTheOutcomeIsNotSaidToBeACancellation() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(16_100)
        assertTrue(rig.controller.dismissIfCurrent(rig.controller.alert.value.runId!!))
        after(10_000)
        assertEquals("Sent", rig.voice.texts.last())
    }

    /** A test on the bench gives way to a real crash. */
    @Test
    fun aRealAlertOverATestStartsAgain() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        after(3_000)
        rig.controller.startCountdown()
        after(1_000)
        assertEquals(listOf("crash, cancel with any button, test", "crash, cancel with any button"), rig.voice.texts)
        assertEquals(3_000L, rig.voice.heard.first().until)
    }

    /** The countdown, its beeps and the SMS are the same whatever becomes of the voice. */
    @Test
    fun aVoiceThatFailsTakesNothingWithIt() = runTest {
        val beeps = mutableListOf<Int>()
        for (speaks in listOf<suspend () -> Boolean>({ true }, { false }, { throw IllegalStateException("no engine") }, { awaitCancellation() })) {
            val rig = Rig(this)
            rig.voice.speaks = speaks
            rig.controller.startCountdown()
            after(16_000)
            assertEquals(CrashAlertState.SosSent(), rig.controller.state.value)
            assertEquals(1, rig.sender.attempts)
            beeps += rig.cues.played.size
            after(60_000)
            assertEquals("the music stayed low", emptyList<Any>(), rig.focus.held)
        }
        assertEquals(1, beeps.toSet().size)
    }

    /** One phrase that fails must not silence the ones after it. */
    @Test
    fun aFailedPhraseDoesNotSilenceTheNext() = runTest {
        val rig = Rig(this)
        rig.voice.speaks = { if (rig.voice.asked == 1) throw IllegalStateException("starting") else true }
        rig.controller.startCountdown()
        after(20_000)
        assertEquals(listOf("5 left", "Sent"), rig.voice.texts.takeLast(2))
    }

    /** The first time ever, an engine may need longer than one try to unpack its voice. */
    @Test
    fun howToCancelIsStillSaidWhenTheEngineTakesLongToBeReady() = runTest {
        val rig = Rig(this, 30)
        rig.voice.speaks = { if (rig.voice.asked <= 2) awaitCancellation() else true }
        rig.controller.startCountdown()
        after(35_000)
        assertEquals("crash, cancel with any button", rig.voice.texts.first())
    }

    /** From the first beep to the last word the music stays low, and not a moment longer. */
    @Test
    fun theMusicIsKeptLowForTheWholeCountdown() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(100)
        repeat(14) {
            assertEquals(1, rig.focus.held.size)
            after(1_000)
        }
        after(10_000)
        assertEquals(emptyList<Any>(), rig.focus.held)
        assertTrue(rig.rests >= 1)
    }

    /** Whatever a page was saying is cut before every phrase of the alert. */
    @Test
    fun itHushesTheOthersFirst() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        after(20_000)
        assertEquals(rig.voice.asked, rig.hushed)
        assertTrue(rig.hushed >= 4)
    }

    @Test
    fun withNoAlertItSaysNothing() = runTest {
        val rig = Rig(this)
        after(60_000)
        assertEquals(0, rig.voice.asked)
        assertEquals(emptyList<Any>(), rig.focus.requests)
    }
}
