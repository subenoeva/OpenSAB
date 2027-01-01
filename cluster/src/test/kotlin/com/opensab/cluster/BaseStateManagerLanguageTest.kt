package com.opensab.cluster

import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page has no say in the language, so it is the engine that draws it again when that changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerLanguageTest {

    @Test
    fun thePageOnScreenIsDrawnAgainInTheNewLanguageWithoutLeavingIt() = runTest(UnconfinedTestDispatcher()) {
        val language = MutableStateFlow<String?>(null)
        val page = StubPageProvider("Menu", LiveScreenPresets.music(1, "Music", "Yesterday", "The Beatles", playing = true))
        val projector = RecordingScreenProjector()
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { page },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = NoInterruptions,
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            language = language,
            routeWriter = englishRouteWriter,
        )
        val input = FakeInputDispatcher()
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        val before = projector.frames.size
        assertTrue(before > 0)

        language.value = "it"
        runCurrent()
        assertEquals(before + 1, projector.frames.size)
        assertSame(page, engine.stack.peek())

        language.value = "it"
        runCurrent()
        assertEquals("the same language is not a change", before + 1, projector.frames.size)
    }

    /** The words of the help do change here, so only a page that is told it changed would cut it. */
    @Test
    fun anotherLanguageIsNotAnotherPage() = runTest(UnconfinedTestDispatcher()) {
        val language = MutableStateFlow<String?>(null)
        val frame = LiveScreenPresets.music(1, "Music", "Yesterday", "The Beatles", playing = true)
        val page = object : PageProvider by StubPageProvider("Menu", frame), SpeakingPage {
            override val speech = flowOf(listOf(SpeechRequest(SpeechToken.MUSIC_LOADING)))
        }
        var cut = false
        val said = mutableListOf<String>()
        val voice = PageVoice(
            resolver = object : SpeechTextResolver {
                override fun resolve(request: SpeechRequest) = ""
                override fun help(request: SpeechRequest) = "help in ${language.value}"
            },
            synthesizer = object : SpeechSynthesizer {
                override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean {
                    said += text
                    onStart()
                    try {
                        awaitCancellation()
                    } finally {
                        cut = true
                    }
                }
                override fun stop() = Unit
            },
            audioFocus = NoAudioFocus,
            verbosity = { VoiceVerbosity.ADVANCED },
            inCall = flowOf(false),
            sessionScope = backgroundScope,
        )
        val projector = RecordingScreenProjector()
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { page },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = NoInterruptions,
            pageVoice = voice,
            cuePlayer = NoCuePlayer,
            language = language,
            routeWriter = englishRouteWriter,
        )
        val input = FakeInputDispatcher()
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertEquals(listOf("help in null"), said)
        val before = projector.frames.size

        language.value = "it"
        runCurrent()

        assertEquals(before + 1, projector.frames.size)
        assertFalse("the phrase goes on", cut)
    }
}
