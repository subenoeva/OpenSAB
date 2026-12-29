package com.opensab.cluster

import com.opensab.domain.speech.SpeechHelp
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.flow.flowOf
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.MockSpeechSynthesizer
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class PageVoiceVerbosityTest {

    private val header = SpeechRequest(
        SpeechToken.WEATHER_FORECAST_MESSAGE,
        SpeechArg.Text("Vigo")
    )

    private class RecordingVerbosityResolver : SpeechTextResolver {
        val asked = mutableListOf<String>()

        override fun resolve(request: SpeechRequest): String = "The weather in Vigo".also { asked += "words" }

        override fun help(request: SpeechRequest): String = "Press Select for forecast.".also { asked += "help" }
    }

    @Test
    fun inNoneModeZeroCallsToSynthesizerAndAudioFocus() = runTest {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer()
        val resolver = RecordingVerbosityResolver()
        val voice = PageVoice(
            resolver = resolver,
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { VoiceVerbosity.NONE },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )

        voice.say(listOf(header))

        assertTrue("synthesizer must not be called in NONE mode", synthesizer.utterances.isEmpty())
        assertTrue("audio focus must not be requested in NONE mode", focus.requests.isEmpty())
        assertTrue("resolver must not be called in NONE mode", resolver.asked.isEmpty())
    }

    @Test
    fun inStandardModeSpeaksEssentialTextOnly() = runTest {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer()
        val resolver = RecordingVerbosityResolver()
        val voice = PageVoice(
            resolver = resolver,
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { VoiceVerbosity.STANDARD },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )

        voice.say(listOf(header))

        assertEquals(listOf(AudioFocusKind.TRANSIENT_MAY_DUCK), focus.requests)
        assertEquals(listOf("The weather in Vigo"), synthesizer.utterances.map { it.text })
        assertEquals(listOf("words"), resolver.asked)
    }

    @Test
    fun inAdvancedModeSpeaksEssentialPlusHelpText() = runTest {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer()
        val resolver = RecordingVerbosityResolver()
        val voice = PageVoice(
            resolver = resolver,
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { VoiceVerbosity.ADVANCED },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )

        voice.say(listOf(header))

        assertEquals(listOf(AudioFocusKind.TRANSIENT_MAY_DUCK), focus.requests)
        assertEquals(
            listOf("The weather in Vigo", "Press Select for forecast."),
            synthesizer.utterances.map { it.text }
        )
        assertEquals(listOf("words", "help"), resolver.asked.distinct())
    }

    @Test
    fun changingVerbosityBetweenCallsTakesImmediateEffect() = runTest {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer()
        val resolver = RecordingVerbosityResolver()
        var currentMode = VoiceVerbosity.NONE
        val voice = PageVoice(
            resolver = resolver,
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { currentMode },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )

        voice.say(listOf(header))
        assertEquals(0, synthesizer.utterances.size)

        currentMode = VoiceVerbosity.ADVANCED
        voice.say(listOf(header))
        assertEquals(
            listOf("The weather in Vigo", "Press Select for forecast."),
            synthesizer.utterances.map { it.text }
        )
    }

    @Test
    fun cleanCancellationInAdvancedModeReleasesAudioFocus() = runTest {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer().apply { speaksUntilStopped = true }
        val resolver = RecordingVerbosityResolver()
        val voice = PageVoice(
            resolver = resolver,
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { VoiceVerbosity.ADVANCED },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )

        val job = launch { voice.say(listOf(header)) }
        runCurrent()
        assertEquals(listOf(AudioFocusKind.TRANSIENT_MAY_DUCK), focus.held)

        job.cancelAndJoin()
        advanceTimeBy(500.milliseconds)
        runCurrent()
        assertTrue("Focus lease must be abandoned on cancellation", focus.held.isEmpty())
        assertEquals(listOf(AudioFocusKind.TRANSIENT_MAY_DUCK), focus.abandoned)
    }

    private suspend fun TestScope.saidWithQuietMenus(level: VoiceVerbosity, vararg scripts: List<SpeechRequest>): Pair<List<String>, Int> {
        val focus = RecordingAudioFocus()
        val synthesizer = MockSpeechSynthesizer()
        val voice = PageVoice(
            resolver = object : SpeechTextResolver {
                override fun resolve(request: SpeechRequest) = if (request.token == SpeechToken.HELP_ONLY) "" else request.token.name
                override fun help(request: SpeechRequest) = "help"
            },
            synthesizer = synthesizer,
            audioFocus = focus,
            verbosity = { level },
            readMenusAloud = { false },
            sessionScope = backgroundScope,
            inCall = flowOf(false)
        )
        scripts.forEach { voice.say(it) }
        return synthesizer.utterances.map { it.text } to focus.requests.size
    }

    @Test
    fun quietMenusSayNothingOfAMenuNorItsHelpNorDuckTheMusic() = runTest {
        for (level in VoiceVerbosity.entries) {
            val said = saidWithQuietMenus(
                level,
                listOf(SpeechRequest(SpeechToken.ROOT_CALL)),
                listOf(
                    SpeechRequest(SpeechToken.MENU_TITLE, SpeechArg.Text("Phone")),
                    SpeechRequest(SpeechToken.CALL_MENU_VOICE),
                    SpeechRequest.helpOnly(SpeechHelp.LIST)
                )
            )
            assertEquals("$level", emptyList<String>() to 0, said)
        }
    }

    @Test
    fun quietMenusLeaveTheRestOfTheVoiceAsItWas() = runTest {
        val spoken = SpeechToken.entries.filter { !it.isMenuEntry && it != SpeechToken.HELP_ONLY }
        val scripts = spoken.map { token -> listOf(SpeechRequest(token, List(token.arity) { SpeechArg.Text("x") })) }.toTypedArray()

        assertEquals(emptyList<String>(), saidWithQuietMenus(VoiceVerbosity.NONE, *scripts).first)
        assertEquals(spoken.map { it.name }, saidWithQuietMenus(VoiceVerbosity.STANDARD, *scripts).first)
        assertEquals(spoken.flatMap { listOf(it.name, "help") }, saidWithQuietMenus(VoiceVerbosity.ADVANCED, *scripts).first)
    }

    /** Written out, so that a token that changes sides is a decision and not a slip. */
    @Test
    fun callsMessagesWeatherAndDirectionsAreNotMenus() {
        val heard = listOf(
            SpeechToken.CALL_RINGING, SpeechToken.CALL_RINGING_UNKNOWN, SpeechToken.CALL_NOT_PLACED,
            SpeechToken.MESSAGE_PROMPT, SpeechToken.MESSAGE_PROMPT_SHORT, SpeechToken.MESSAGE_READ, SpeechToken.MESSAGE_READ_SUMMARY,
            SpeechToken.MESSAGE_CONFIRM, SpeechToken.QUICK_MESSAGE_CONFIRM, SpeechToken.MESSAGE_SENT, SpeechToken.MESSAGE_NOT_SENT,
            SpeechToken.NAV_MANEUVER, SpeechToken.NAV_CONFIRM, SpeechToken.NAV_FAILED,
            SpeechToken.WEATHER_FORECAST_MESSAGE, SpeechToken.WEATHER_CURRENT_LINE, SpeechToken.WEATHER_FORECAST_LINE,
            SpeechToken.RIDE_SUMMARY, SpeechToken.RIDE_SUMMARY_HOURS, SpeechToken.RIDE_STOPPED, SpeechToken.RIDE_STARTED,
            SpeechToken.RIDE_SPOT_MARKED, SpeechToken.RIDE_SPOT_NO_GPS, SpeechToken.RIDE_ENDED, SpeechToken.RIDE_NOTHING_TO_SAVE,
        )
        assertEquals(emptyList<SpeechToken>(), heard.filter { it.isMenuEntry })
        val menus = SpeechToken.entries.filter { it.name.startsWith("ROOT_") || "MENU" in it.name }
        assertEquals(emptyList<SpeechToken>(), menus.filterNot { it.isMenuEntry })
    }
}
