package com.opensab.cluster

import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An engine that takes a phrase and answers late, wrong or never must not take the voice with it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PageVoiceDeadlineTest {

    /** One phrase in the hands of the engine, which answers only what the test makes it answer. */
    private class Asked(val text: String, val start: () -> Unit) {
        val end = CompletableDeferred<Boolean>()
    }

    private class ManualSynthesizer : SpeechSynthesizer {
        val asked = mutableListOf<Asked>()
        override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean =
            Asked(text, onStart).also { asked += it }.end.await()

        override fun stop() = Unit
        val texts get() = asked.map { it.text }
    }

    private object Naming : SpeechTextResolver {
        override fun resolve(request: SpeechRequest) =
            (request.args.firstOrNull() as? SpeechArg.Text)?.value ?: ""
        override fun help(request: SpeechRequest) = request.help?.let { "?$it" }
    }

    private val engine = ManualSynthesizer()
    private val focus = RecordingAudioFocus()
    private var heard = 0
    private val help = SpeechRequest.helpOnly(SpeechHelp.LEAVE)
    private fun says(text: String) = SpeechRequest(SpeechToken.MESSAGE_READ, SpeechArg.Text(text))

    private fun TestScope.voice() = PageVoice(
        Naming, engine, focus, { VoiceVerbosity.ADVANCED }, flowOf(false), sessionScope = backgroundScope
    )

    @Test
    fun `an engine that never answers does not hold the script, the focus or the help`() = runTest {
        val job = launch { voice().say(listOf(says("title"), help)) { heard++ } }

        advanceTimeBy(1.minutes)

        assertEquals(listOf("title", "?LEAVE"), engine.texts)
        assertTrue(job.isCompleted)
        assertTrue(focus.held.isEmpty())
        assertEquals(0, heard)
    }

    @Test
    fun `a phrase that starts and never ends is let go, and not as heard`() = runTest {
        val job = launch { voice().say(listOf(help)) { heard++ } }
        runCurrent()
        engine.asked.single().start()

        advanceTimeBy(1.minutes)

        assertTrue(job.isCompleted)
        assertEquals(0, heard)
    }

    @Test
    fun `a long message has the time it takes`() = runTest {
        val message = "word ".repeat(200)
        launch { voice().say(listOf(says(message), help)) { heard++ } }
        runCurrent()
        engine.asked.single().start()

        advanceTimeBy(100.seconds) // ten characters a second, slower than any normal voice
        assertEquals("still reading", listOf(message), engine.texts)

        engine.asked.single().end.complete(true)
        runCurrent()
        engine.asked.last().start()
        engine.asked.last().end.complete(true)
        runCurrent()
        assertEquals(1, heard)
    }

    @Test
    fun `a phrase that starts and fails is not heard`() = runTest {
        launch { voice().say(listOf(help)) { heard++ } }
        runCurrent()
        engine.asked.single().start()
        engine.asked.single().end.complete(false)
        runCurrent()

        assertEquals(0, heard)
    }

    @Test
    fun `a late start of another phrase confirms nothing`() = runTest {
        val voice = voice()
        launch { voice.say(listOf(SpeechRequest.helpOnly(SpeechHelp.OPEN), help)) { heard++ } }
        runCurrent()
        engine.asked[0].end.complete(false)
        runCurrent()
        assertEquals(listOf("?OPEN", "?LEAVE"), engine.texts)

        repeat(2) { engine.asked[0].start() }
        runCurrent()
        voice.skipHelp()
        runCurrent()

        assertEquals(0, heard)
        assertFalse("the second phrase never sounded", heard > 0)
    }
}
