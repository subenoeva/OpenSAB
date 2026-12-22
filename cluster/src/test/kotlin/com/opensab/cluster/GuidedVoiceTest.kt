package com.opensab.cluster

import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** When the button help is said, when it is cut and when it is not repeated. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuidedVoiceTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    /** Names what would be said: the token, and the help with a `?` in front. */
    private object NamingResolver : SpeechTextResolver {
        override fun resolve(request: SpeechRequest): String =
            if (request.token == SpeechToken.HELP_ONLY) "" else request.token.name

        override fun help(request: SpeechRequest): String = "?" + (request.help?.name ?: request.token.name)
    }

    /** Stays on the phrases in [endless] until they are cut. */
    private class HoldingSynthesizer(var endless: (String) -> Boolean = { false }) : SpeechSynthesizer {
        val said = mutableListOf<String>()
        val cut = mutableListOf<String>()

        override suspend fun speak(text: String, locale: Locale?) {
            said += text
            if (!endless(text)) return
            try {
                awaitCancellation()
            } finally {
                cut += text
            }
        }

        override fun stop() = Unit

        fun takeSaid(): List<String> = said.toList().also { said.clear() }
    }

    private class Claims : InterruptSource {
        val page = MutableStateFlow<PageProvider?>(null)
        override val interrupting: Flow<PageProvider?> = page
    }

    private inner class Rig(
        scope: CoroutineScope,
        verbosity: VoiceVerbosity = VoiceVerbosity.ADVANCED,
        volumeControl: Boolean = true
    ) {
        val input = FakeInputDispatcher()
        val voice = HoldingSynthesizer()
        val focus = RecordingAudioFocus()
        val mirror = ProjectionMirror()
        val claims = Claims()
        val inCall = MutableStateFlow(false)
        val music = MutableStateFlow(MusicState(status = PlaybackStatus.PLAYING))
        private val projector = RecordingScreenProjector()
        private val stub = StubPageProvider("stub", LiveScreenPresets.idle(1))

        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = claims,
            pageVoice = PageVoice(
                resolver = NamingResolver,
                synthesizer = voice,
                audioFocus = focus,
                verbosity = { verbosity },
                inCall = inCall,
                sessionScope = scope
            ),
            rootPageFactory = {
                RootMenuPageProvider(
                    entries = allRootMenuEntries(),
                    pageFactory = { item ->
                        if (item != RootMenuItem.MUSIC) stub else MusicPageProvider(
                            musicState = music,
                            copy = englishClusterText,
                            volumeControl = MutableStateFlow(volumeControl),
                            autoReturnTimeout = MutableStateFlow(null),
                            musicManager = null
                        )
                    },
                    copy = englishClusterText,
                    musicState = null,
                    navInstruction = null,
                    activeCall = null,
                    currentWeather = null,
                    currentMessage = null,
                    musicLoadingPageFactory = null,
                    messageMenuPageFactory = null
                )
            },
            cuePlayer = NoCuePlayer
        )

        suspend fun openMusic() {
            input.enterMode(DashboardMode.SAB_MODE)
            repeat(RootMenuItem.entries.indexOf(RootMenuItem.MUSIC)) { input.press(FunctionId.NEXT) }
            voice.said.clear()
            input.press(FunctionId.SELECT)
        }

        fun call(): PageProvider = StubPageProvider("CallPage", LiveScreenPresets.idle(1))
    }

    private fun rig(
        verbosity: VoiceVerbosity = VoiceVerbosity.ADVANCED,
        volumeControl: Boolean = true
    ) = Rig(testScope.backgroundScope, verbosity, volumeControl)
        .also { it.engine.start(it.input, testScope.backgroundScope) }

    @Test
    fun `the carousel explains itself once per session and then only its entries`() = testScope.runTest {
        val rig = rig()

        rig.input.enterMode(DashboardMode.SAB_MODE)
        assertEquals(listOf("ROOT_WEATHER_EMPTY", "?CAROUSEL"), rig.voice.takeSaid())

        rig.input.press(FunctionId.NEXT)
        rig.input.press(FunctionId.PREVIOUS)
        assertEquals(
            listOf("ROOT_NAVIGATION", "?ROOT_NAVIGATION", "ROOT_WEATHER_EMPTY", "?ROOT_WEATHER_EMPTY"),
            rig.voice.takeSaid()
        )

        rig.engine.start(rig.input, backgroundScope)
        assertEquals(listOf("ROOT_WEATHER_EMPTY", "?CAROUSEL"), rig.voice.takeSaid())
    }

    @Test
    fun `music says what its keys do, and follows the volume setting`() = testScope.runTest {
        val withVolume = rig().apply { openMusic() }
        val without = rig(volumeControl = false).apply { openMusic() }

        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_LIVE"), withVolume.voice.said)
        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_WITHOUT_VOLUME"), without.voice.said)
    }

    @Test
    fun `a new song and a redraw repeat nothing`() = testScope.runTest {
        val rig = rig().apply { openMusic() }
        rig.voice.said.clear()

        rig.music.value = MusicState(TrackMetadata(title = "Next one"), PlaybackStatus.PLAYING)
        rig.engine.invalidate()

        assertEquals(emptyList<String>(), rig.voice.said)
    }

    @Test
    fun `coming back from an interruption does not repeat the help, entering again does`() = testScope.runTest {
        val rig = rig().apply { openMusic() }
        rig.voice.said.clear()

        rig.claims.page.value = rig.call()
        rig.claims.page.value = null
        assertEquals("after a call", listOf("MUSIC_LIVE"), rig.voice.takeSaid())

        rig.input.enterMode(DashboardMode.HU_MODE)
        rig.input.enterMode(DashboardMode.SAB_MODE)
        assertEquals("after the cluster took its screen", listOf("MUSIC_LIVE"), rig.voice.takeSaid())

        rig.input.press(FunctionId.MENU)
        assertEquals(listOf("ROOT_MUSIC", "?ROOT_MUSIC"), rig.voice.takeSaid())
        rig.input.press(FunctionId.SELECT)
        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_LIVE"), rig.voice.takeSaid())
    }

    @Test
    fun `the help comes back with the first press after an interruption`() = testScope.runTest {
        val rig = rig()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.claims.page.value = rig.call()
        rig.claims.page.value = null
        rig.voice.said.clear()

        rig.input.press(FunctionId.NEXT)

        assertEquals(listOf("ROOT_NAVIGATION", "?ROOT_NAVIGATION"), rig.voice.said)
    }

    @Test
    fun `any press cuts the help, even one that does not move the page`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.input.press(FunctionId.VOLUME_UP)

        assertEquals(listOf("?MUSIC_LIVE"), rig.voice.cut)
    }

    @Test
    fun `a press during the information keeps it and drops the help`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "MUSIC_LIVE" }
        rig.openMusic()

        rig.input.press(FunctionId.VOLUME_UP)

        assertEquals(listOf("MUSIC_LIVE"), rig.voice.said)
        assertEquals(emptyList<String>(), rig.voice.cut)
    }

    @Test
    fun `a call that goes live cuts the help and keeps the voice quiet`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.inCall.value = true
        assertEquals(listOf("?MUSIC_LIVE"), rig.voice.cut)

        rig.voice.said.clear()
        rig.input.press(FunctionId.MENU)
        assertEquals(emptyList<String>(), rig.voice.said)
    }

    @Test
    fun `STANDARD never says help and NONE never says anything`() = testScope.runTest {
        val standard = rig(VoiceVerbosity.STANDARD).apply { openMusic() }
        val none = rig(VoiceVerbosity.NONE).apply { openMusic() }

        assertEquals(listOf("MUSIC_LIVE"), standard.voice.said)
        assertEquals(emptyList<String>(), none.voice.said)
    }

    @Test
    fun `a cluster that keeps its screen is explained once per session`() = testScope.runTest {
        val rig = rig()
        assertEquals("nothing while the wait lasts", emptyList<String>(), rig.voice.said)

        rig.mirror.publishGrantOverdue()
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.takeSaid())

        rig.mirror.markHandoverRequested()
        rig.mirror.publishGrantOverdue()
        assertEquals("a second wait of the same session", emptyList<String>(), rig.voice.said)

        rig.engine.start(rig.input, backgroundScope)
        rig.mirror.publishGrantOverdue()
        assertEquals("a new session", listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.said)
    }

    @Test
    fun `a cluster that handed the screen over is never explained`() = testScope.runTest {
        val rig = rig()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.enterMode(DashboardMode.HU_MODE)
        rig.voice.said.clear()

        rig.mirror.publishGrantOverdue()

        assertEquals(emptyList<String>(), rig.voice.said)
    }

    @Test
    fun `the handover cuts the explanation short`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?CLUSTER_KEEPS_SCREEN" }
        rig.mirror.publishGrantOverdue()

        rig.input.enterMode(DashboardMode.SAB_MODE)

        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.cut)
    }

    /** The crash countdown claims the screen like any other interruption, even in HU mode. */
    @Test
    fun `an alert waiting for the screen silences the explanation`() = testScope.runTest {
        val before = rig()
        before.claims.page.value = StubPageProvider("CrashCountdown", LiveScreenPresets.idle(1))
        before.mirror.publishGrantOverdue()
        assertEquals(emptyList<String>(), before.voice.said)

        val during = rig()
        during.voice.endless = { it == "?CLUSTER_KEEPS_SCREEN" }
        during.mirror.publishGrantOverdue()
        during.claims.page.value = StubPageProvider("CrashCountdown", LiveScreenPresets.idle(1))
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), during.voice.cut)
    }

    @Test
    fun `STANDARD does not duck the music for a script that is only help`() = testScope.runTest {
        val rig = rig(VoiceVerbosity.STANDARD)

        rig.mirror.publishGrantOverdue()

        assertEquals(emptyList<String>(), rig.voice.said)
        assertTrue(rig.focus.requests.isEmpty())
    }

    @Test
    fun `the help is said in the rider's language after a message in another one`() = testScope.runTest {
        val locales = mutableListOf<Locale?>()
        val voice = PageVoice(
            resolver = NamingResolver,
            synthesizer = object : SpeechSynthesizer {
                override suspend fun speak(text: String, locale: Locale?) { locales += locale }
                override fun stop() = Unit
            },
            audioFocus = RecordingAudioFocus(),
            verbosity = { VoiceVerbosity.ADVANCED },
            inCall = MutableStateFlow(false),
            sessionScope = backgroundScope
        )

        voice.say(listOf(SpeechRequest(SpeechToken.MUSIC_LOADING, locale = Locale.CHINESE, help = SpeechHelp.LEAVE)))

        assertEquals(listOf(Locale.CHINESE, null), locales)
    }
}
