package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechArg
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
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the button help is said, when it is cut and when it is not repeated. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuidedVoiceTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    /** Names what would be said: the token, and the help with a `?` in front. */
    private object NamingResolver : SpeechTextResolver {
        override fun resolve(request: SpeechRequest): String =
            if (request.token == SpeechToken.HELP_ONLY) "" else request.token.name

        override fun help(request: SpeechRequest): String? =
            if (request.token == SpeechToken.NAV_MANEUVER) null else "?" + (request.help?.name ?: request.token.name)
    }

    /**
     * Stays on the phrases in [endless] until they are cut or [finish] is called. Those in [refused]
     * never sound, and those in [starting] wait for an engine that is not ready.
     */
    private class HoldingSynthesizer(var endless: (String) -> Boolean = { false }) : SpeechSynthesizer {
        val said = mutableListOf<String>()
        val cut = mutableListOf<String>()
        var refused: (String) -> Boolean = { false }
        var starting: (String) -> Boolean = { false }
        private var end = CompletableDeferred<Unit>()

        fun finish() {
            endless = { false }
            end.complete(Unit)
        }

        override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean {
            if (refused(text)) return false
            if (starting(text)) awaitCancellation()
            said += text
            onStart()
            if (!endless(text)) return true
            end = CompletableDeferred()
            try {
                end.await()
            } catch (e: CancellationException) {
                cut += text
                throw e
            }
            return true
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
        volumeControl: Boolean = true,
        entries: StateFlow<List<RootMenuEntry>> = allRootMenuEntries()
    ) {
        val volumeControl = MutableStateFlow(volumeControl)
        val input = FakeInputDispatcher()
        val voice = HoldingSynthesizer()
        val focus = RecordingAudioFocus()
        val mirror = ProjectionMirror()
        val claims = Claims()
        val inCall = MutableStateFlow(false)
        val music = MutableStateFlow(MusicState(status = PlaybackStatus.PLAYING))
        val call = MutableStateFlow<CallInfo?>(null)
        val instruction = MutableStateFlow<NavInstruction?>(
            NavInstruction("300 m", "Main St", "300 m", ManeuverType.UNKNOWN)
        )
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
                    navigationStop = null,
                    entries = entries,
                    pageFactory = { item ->
                        when (item) {
                            RootMenuItem.MUSIC -> MusicPageProvider(
                                musicState = music,
                                copy = englishClusterText,
                                volumeControl = this.volumeControl,
                                autoReturnTimeout = MutableStateFlow(null),
                                musicManager = null
                            )
                            RootMenuItem.NAVIGATION -> NavigationPageProvider(
                                navInstruction = instruction,
                                copy = englishClusterText,
                                navigationManager = null,
                                volumeSource = null,
                                navigationStop = null,
                                routeWriter = englishRouteWriter
                            )
                            else -> stub
                        }
                    },
                    copy = englishClusterText,
                    musicState = null,
                    navInstruction = null,
                    activeCall = call,
                    currentWeather = null,
                    currentMessage = null,
                    musicLoadingPageFactory = null,
                    messageMenuPageFactory = null,
                    routeWriter = englishRouteWriter
                )
            },
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter
        )

        suspend fun openMusic() {
            input.enterMode(DashboardMode.SAB_MODE)
            repeat(RootMenuItem.entries.indexOf(RootMenuItem.MUSIC)) { input.press(FunctionId.NEXT) }
            voice.said.clear()
            input.press(FunctionId.SELECT)
        }

        fun callPage(): PageProvider = StubPageProvider("CallPage", LiveScreenPresets.idle(1))
    }

    private fun rig(
        verbosity: VoiceVerbosity = VoiceVerbosity.ADVANCED,
        volumeControl: Boolean = true,
        entries: StateFlow<List<RootMenuEntry>> = allRootMenuEntries()
    ) = Rig(testScope.backgroundScope, verbosity, volumeControl, entries)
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
    fun `the ride entry says its name`() = testScope.runTest {
        val rig = rig(entries = MutableStateFlow(listOf(RootMenuEntry.RIDE)))

        rig.input.enterMode(DashboardMode.SAB_MODE)

        assertEquals(listOf("ROOT_RIDE", "?ROOT_RIDE"), rig.voice.takeSaid())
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

        rig.claims.page.value = rig.callPage()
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
        rig.claims.page.value = rig.callPage()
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

    /** An entry chosen by touch is explained like one reached with the handlebar. */
    @Test
    fun `an entry chosen on the phone cuts the help and gives its own`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?CAROUSEL" }
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.voice.said.clear()

        rig.input.injectMirrorSelection(1, (rig.mirror.state.value as MirrorState.Projecting).renderToken)

        assertEquals(listOf("?CAROUSEL"), rig.voice.cut)
        assertEquals(listOf("ROOT_NAVIGATION", "?ROOT_NAVIGATION"), rig.voice.said)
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
    fun `a call that ends before the wait runs out leaves the explanation in place`() = testScope.runTest {
        val rig = rig()
        rig.claims.page.value = rig.callPage()
        rig.claims.page.value = null

        rig.mirror.publishGrantOverdue()

        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.said)
    }

    @Test
    fun `an explanation that an alert prevented or cut is given once the alert is over`() = testScope.runTest {
        val prevented = rig()
        prevented.claims.page.value = prevented.callPage()
        prevented.mirror.publishGrantOverdue()
        prevented.claims.page.value = null
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), prevented.voice.takeSaid())
        prevented.claims.page.value = prevented.callPage()
        prevented.claims.page.value = null
        assertEquals("only once", emptyList<String>(), prevented.voice.said)

        val cut = rig()
        cut.voice.endless = { true }
        cut.mirror.publishGrantOverdue()
        cut.claims.page.value = cut.callPage()
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), cut.voice.cut)
        cut.voice.said.clear()
        cut.claims.page.value = null
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), cut.voice.said)
    }

    @Test
    fun `an explanation due during a call that shows no page waits for the call to end`() = testScope.runTest {
        val rig = rig()
        rig.inCall.value = true
        rig.mirror.publishGrantOverdue()
        assertEquals(emptyList<String>(), rig.voice.said)

        rig.inCall.value = false

        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.said)
        assertTrue("the music comes back during the call", rig.focus.requests.size == 1)
    }

    @Test
    fun `a press cuts the explanation for good`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { true }
        rig.mirror.publishGrantOverdue()
        rig.input.press(FunctionId.NEXT)
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.cut)
        rig.voice.said.clear()

        rig.claims.page.value = rig.callPage()
        rig.claims.page.value = null

        assertEquals(emptyList<String>(), rig.voice.said)
    }

    @Test
    fun `an introduction silenced by a call is given after it`() = testScope.runTest {
        val rig = rig()
        rig.inCall.value = true
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.inCall.value = false
        assertEquals(emptyList<String>(), rig.voice.said)

        rig.input.press(FunctionId.NEXT)
        assertEquals(listOf("ROOT_NAVIGATION", "?CAROUSEL"), rig.voice.takeSaid())

        rig.input.press(FunctionId.NEXT)
        assertEquals(listOf("ROOT_CALL", "?ROOT_CALL"), rig.voice.takeSaid())
    }

    @Test
    fun `an introduction that never got to sound is still pending`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "ROOT_WEATHER_EMPTY" }
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.voice.said.clear()

        rig.input.press(FunctionId.NEXT)

        assertEquals(listOf("ROOT_NAVIGATION", "?CAROUSEL"), rig.voice.said)
    }

    @Test
    fun `an introduction cut by the cluster comes back, one cut by the rider does not`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?CAROUSEL" }
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.enterMode(DashboardMode.HU_MODE)
        rig.voice.said.clear()

        rig.input.enterMode(DashboardMode.SAB_MODE)
        assertEquals(listOf("ROOT_WEATHER_EMPTY", "?CAROUSEL"), rig.voice.takeSaid())

        rig.input.press(FunctionId.NEXT)
        assertEquals(listOf("ROOT_NAVIGATION", "?ROOT_NAVIGATION"), rig.voice.said)
    }

    @Test
    fun `the help of a page is only taken as given when it was heard`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "MUSIC_LIVE" }
        rig.openMusic()
        rig.claims.page.value = rig.callPage()
        rig.voice.endless = { false }
        rig.voice.said.clear()

        rig.claims.page.value = null
        assertEquals("the call came first", listOf("MUSIC_LIVE", "?MUSIC_LIVE"), rig.voice.takeSaid())

        rig.claims.page.value = rig.callPage()
        rig.claims.page.value = null
        assertEquals("already heard", listOf("MUSIC_LIVE"), rig.voice.said)
    }

    @Test
    fun `a repeat without help neither gives the help nor brings it back`() = testScope.runTest {
        val rig = rig()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.press(FunctionId.NEXT)
        rig.voice.endless = { it == "?NAVIGATION_WITHOUT_STOP" }
        rig.voice.said.clear()
        rig.input.press(FunctionId.SELECT)
        assertEquals("the first press only opens the page", listOf("?NAVIGATION_WITHOUT_STOP"), rig.voice.takeSaid())
        rig.input.press(FunctionId.SELECT)
        assertEquals(listOf("NAV_MANEUVER", "NAV_MANEUVER"), rig.voice.takeSaid())

        rig.claims.page.value = rig.callPage()
        rig.claims.page.value = null

        assertEquals("already heard", emptyList<String>(), rig.voice.said)
    }

    @Test
    fun `a script with no help reports none as heard`() = testScope.runTest {
        var heard = 0
        val voice = PageVoice(
            resolver = NamingResolver,
            synthesizer = HoldingSynthesizer(),
            audioFocus = RecordingAudioFocus(),
            verbosity = { VoiceVerbosity.ADVANCED },
            inCall = MutableStateFlow(false),
            sessionScope = backgroundScope
        )

        voice.say(listOf(SpeechRequest(SpeechToken.NAV_MANEUVER, SpeechArg.Text("300 m")))) { heard++ }
        assertEquals(0, heard)

        voice.say(listOf(SpeechRequest.helpOnly(SpeechHelp.LEAVE))) { heard++ }
        assertEquals(1, heard)
    }

    @Test
    fun `paused music says that the key resumes it`() = testScope.runTest {
        val withVolume = rig().apply { openMusic() }
        val without = rig(volumeControl = false).apply { openMusic() }
        for (rig in listOf(withVolume, without)) {
            rig.input.press(FunctionId.MENU)
            rig.music.value = MusicState(status = PlaybackStatus.PAUSED)
            rig.voice.said.clear()
            rig.input.press(FunctionId.SELECT)
        }

        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_PAUSED"), withVolume.voice.said)
        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_PAUSED_WITHOUT_VOLUME"), without.voice.said)
    }

    @Test
    fun `music that stops or starts before the help sounds changes what the help says`() = testScope.runTest {
        val changes = mapOf(
            (PlaybackStatus.PLAYING to PlaybackStatus.PAUSED) to "?MUSIC_PAUSED",
            (PlaybackStatus.PAUSED to PlaybackStatus.PLAYING) to "?MUSIC_LIVE"
        )
        for ((change, help) in changes) {
            val rig = rig()
            rig.voice.endless = { it == "MUSIC_LIVE" }
            rig.music.value = MusicState(status = change.first)
            rig.openMusic()

            rig.music.value = MusicState(status = change.second)
            rig.voice.finish()

            assertEquals(listOf("MUSIC_LIVE", help), rig.voice.said)
        }
    }

    @Test
    fun `music that changes while the help sounds cuts it and says the new one once`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.music.value = MusicState(status = PlaybackStatus.PAUSED)
        assertEquals(listOf("?MUSIC_LIVE"), rig.voice.cut)
        advanceTimeBy(10.seconds)

        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_LIVE", "?MUSIC_PAUSED"), rig.voice.said)
    }

    /** Asked for and not sounding yet: the stretch no check before asking can cover. */
    @Test
    fun `music that changes while the engine holds the help never sounds the old one`() = testScope.runTest {
        val rig = rig()
        rig.voice.starting = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.music.value = MusicState(status = PlaybackStatus.PAUSED)
        rig.voice.starting = { false }
        advanceTimeBy(10.seconds)

        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_PAUSED"), rig.voice.said)
    }

    @Test
    fun `music that keeps changing is waited for`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it.startsWith("?") }
        rig.openMusic()
        rig.voice.said.clear()

        repeat(9) { i ->
            rig.music.value = MusicState(status = if (i % 2 == 0) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING)
            advanceTimeBy(200.milliseconds)
        }
        assertEquals("while it changes", emptyList<String>(), rig.voice.takeSaid())
        assertTrue("the music is not kept down meanwhile", rig.focus.held.isEmpty())
        advanceTimeBy(10.seconds)

        assertEquals("once it settles", listOf("?MUSIC_PAUSED"), rig.voice.said)
    }

    @Test
    fun `a song change that leaves the help as it was does not cut it`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.music.value = MusicState(TrackMetadata(title = "Next one"), PlaybackStatus.PLAYING)
        advanceTimeBy(5.seconds)

        assertEquals(emptyList<String>(), rig.voice.cut)
    }

    @Test
    fun `turning the handlebar volume off while the help sounds changes it`() = testScope.runTest {
        val rig = rig()
        rig.voice.endless = { it == "?MUSIC_LIVE" }
        rig.openMusic()

        rig.volumeControl.value = false
        advanceTimeBy(5.seconds)

        assertEquals(listOf("MUSIC_LIVE", "?MUSIC_LIVE", "?MUSIC_WITHOUT_VOLUME"), rig.voice.said)
    }

    @Test
    fun `a carousel entry that changes before its help sounds says what it opens now`() = testScope.runTest {
        val rig = rig()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.press(FunctionId.NEXT)
        rig.voice.said.clear()
        rig.voice.endless = { it == "ROOT_CALL" }

        rig.input.press(FunctionId.NEXT)
        rig.call.value = CallInfo(callerName = "Ana", callerNumber = "", status = CallStatus.RINGING)
        rig.voice.finish()

        assertEquals(listOf("ROOT_CALL", "?OPEN"), rig.voice.said)
    }

    @Test
    fun `help the engine refuses is still owed`() = testScope.runTest {
        val rig = rig()
        rig.voice.refused = { it == "?CAROUSEL" || it == "?CLUSTER_KEEPS_SCREEN" }
        rig.mirror.publishGrantOverdue()
        rig.claims.page.value = rig.callPage()
        rig.voice.refused = { it == "?CAROUSEL" }
        rig.claims.page.value = null
        assertEquals(listOf("?CLUSTER_KEEPS_SCREEN"), rig.voice.takeSaid())

        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.voice.refused = { false }
        rig.voice.said.clear()
        rig.input.press(FunctionId.NEXT)
        assertEquals(listOf("ROOT_NAVIGATION", "?CAROUSEL"), rig.voice.said)
    }

    @Test
    fun `a press while the engine is not ready does not count the help as heard`() = testScope.runTest {
        val rig = rig()
        rig.voice.starting = { it == "?CAROUSEL" }
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.voice.starting = { false }
        rig.voice.said.clear()

        rig.input.press(FunctionId.NEXT)

        assertEquals(listOf("ROOT_NAVIGATION", "?CAROUSEL"), rig.voice.said)
    }

    @Test
    fun `a carousel of one entry does not offer to move`() = testScope.runTest {
        val rig = rig(entries = MutableStateFlow(listOf(RootMenuEntry.MUSIC)))

        rig.input.enterMode(DashboardMode.SAB_MODE)

        assertEquals(listOf("ROOT_MUSIC", "?ROOT_MUSIC"), rig.voice.said)
    }

    @Test
    fun `with a call ringing the phone entry opens it, not the call menu`() = testScope.runTest {
        val rig = rig()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.input.press(FunctionId.NEXT)
        rig.call.value = CallInfo(callerName = "Ana", callerNumber = "", status = CallStatus.RINGING)
        rig.voice.said.clear()

        rig.input.press(FunctionId.NEXT)

        assertEquals(listOf("ROOT_CALL", "?OPEN"), rig.voice.said)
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
            resolver = SwitchableSpeech(Locale.ITALIAN),
            synthesizer = object : SpeechSynthesizer {
                override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean = locales.add(locale)
                override fun stop() = Unit
            },
            audioFocus = RecordingAudioFocus(),
            verbosity = { VoiceVerbosity.ADVANCED },
            inCall = MutableStateFlow(false),
            sessionScope = backgroundScope
        )

        voice.say(listOf(SpeechRequest(SpeechToken.MUSIC_LOADING, locale = Locale.CHINESE, help = SpeechHelp.LEAVE)))

        assertEquals(listOf(Locale.CHINESE, Locale.ITALIAN), locales)
    }

    private fun TestScope.helper(speech: SpeechTextResolver, voice: HoldingSynthesizer) = PageVoice(
        resolver = speech,
        synthesizer = voice,
        audioFocus = RecordingAudioFocus(),
        verbosity = { VoiceVerbosity.ADVANCED },
        inCall = MutableStateFlow(false),
        sessionScope = backgroundScope
    )

    @Test
    fun `another language lets the help finish and the rest comes in the new one`() = testScope.runTest {
        val speech = SwitchableSpeech(Locale.GERMAN)
        val synthesizer = HoldingSynthesizer { it == "?de:LEAVE" }
        val voice = helper(speech, synthesizer)
        backgroundScope.launch { voice.say(List(2) { SpeechRequest.helpOnly(SpeechHelp.LEAVE) }) }

        speech.language = Locale.ITALIAN
        voice.pageChanged()
        assertEquals(emptyList<String>(), synthesizer.cut)

        synthesizer.finish()
        assertEquals(listOf("?de:LEAVE", "?it:LEAVE"), synthesizer.said)
    }

    @Test
    fun `a button that does something else still cuts the help, and the new one comes in the language of now`() = testScope.runTest {
        val speech = SwitchableSpeech(Locale.GERMAN)
        val synthesizer = HoldingSynthesizer { it == "?de:LEAVE" }
        val voice = helper(speech, synthesizer)
        var button = SpeechHelp.LEAVE
        backgroundScope.launch {
            voice.say(listOf(SpeechRequest.helpOnly(SpeechHelp.LEAVE)), helpNow = { SpeechRequest.helpOnly(button) })
        }

        button = SpeechHelp.CAROUSEL
        speech.language = Locale.ITALIAN
        voice.pageChanged()
        assertEquals(listOf("?de:LEAVE"), synthesizer.cut)

        advanceTimeBy(401.milliseconds)
        assertEquals("?it:CAROUSEL", synthesizer.said.last())
    }
}
