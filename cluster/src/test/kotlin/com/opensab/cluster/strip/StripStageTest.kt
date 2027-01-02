package com.opensab.cluster.strip

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.InterruptSource
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PageProvider
import com.opensab.cluster.PopUpPress
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageContactSelectPageProvider
import com.opensab.cluster.message.MessageMenuPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.message.QuickMessagePageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.music.MusicErrorPageProvider
import com.opensab.cluster.music.MusicLoadingPageProvider
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.music.VolumePageProvider
import com.opensab.cluster.music.musicAutoReturnOff
import com.opensab.cluster.music.volumeControlOn
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.ride.RecordingRideController
import com.opensab.cluster.ride.RideActionsPageProvider
import com.opensab.cluster.ride.RidePageProvider
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.MockContactDirectory
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageMenuAccess
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.music.VolumeLevel
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.RecordingNavigationManager
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.PopUpFunction.CALL
import com.opensab.sab.session.projection.PopUpFunction.Companion.IDLE_STRIPS
import com.opensab.sab.session.projection.PopUpFunction.MESSAGE_PREVIEW
import com.opensab.sab.session.projection.PopUpFunction.NAVIGATION
import com.opensab.sab.session.projection.PopUpFunction.NOW_PLAYING
import com.opensab.sab.session.projection.PopUpFunction.RIDE_SUMMARY
import com.opensab.sab.session.projection.PopUpFunction.VOICE_INPUT
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** Which idle strips the engine leaves room for, and when it takes them down. */
@OptIn(ExperimentalCoroutinesApi::class)
class StripStageTest {

    private val recorder = RecordingScreenProjector()
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val instruction = MutableStateFlow<NavInstruction?>(null)
    private val telecom = RecordingTelecomAdapter()
    private val interrupts = object : InterruptSource {
        override val interrupting = MutableStateFlow<PageProvider?>(null)
    }

    /** What reached the cluster, in order. */
    private val order = mutableListOf<String>()
    private val projector = object : ScreenProjector by recorder {
        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            order += "page"
            return recorder.updateBaseScreen(frame)
        }

        override suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt> {
            order += "strip"
            return recorder.showPopUp(function, content)
        }

        override suspend fun clearPopUp(): Result<Receipt> {
            order += "clear"
            return recorder.clearPopUp()
        }
    }

    private fun stub(name: String) = StubPageProvider(name, LiveScreenPresets.music(1, name, "Song", "Artist", true))

    private fun page(name: String, hides: Set<PopUpFunction> = emptySet(), over: Boolean = false): PageProvider =
        object : PageProvider by stub(name) {
            override val hidesIdleStrips = hides
            override val isOver = over
        }

    private var root = page("root")
    private val alert = page("crash", IDLE_STRIPS)
    private val engine = BaseStateManager(
        screenProjector = projector,
        requestIdGenerator = RequestIdGenerator(),
        rootPageFactory = { root },
        capabilities = VehicleCapabilitiesHolder(),
        activeIndicators = ActiveIndicatorsPublisher(projector),
        projectionMirror = mirror,
        interruptSource = interrupts,
        pageVoice = null,
        cuePlayer = NoCuePlayer,
        navInstruction = instruction
    )
    private val band = engine.popUpBand
    private val stage get() = engine.stripStage.value
    private val written get() = recorder.shownPopUps.map { it?.first }

    private val message = PopUpContent("Ana: see you", ColorId.BLUE)
    private val song = PopUpContent("The Band - The Song", ColorId.ORANGE)
    private val ride = PopUpContent("42.3 km", ColorId.GREEN)

    private fun TestScope.start() {
        engine.start(input, backgroundScope)
        runCurrent()
    }

    private suspend fun TestScope.enter(mode: DashboardMode) {
        input.enterMode(mode)
        runCurrent()
    }

    private suspend fun TestScope.project() {
        start()
        enter(DashboardMode.SAB_MODE)
    }

    private fun TestScope.show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress? = null) {
        band.show(function, content, onPress)
        runCurrent()
    }

    private fun TestScope.claim(page: PageProvider?) {
        interrupts.interrupting.value = page
        runCurrent()
    }

    @Test
    fun nothingHasRoomBeforeTheScreenIsGranted() = runTest {
        start()
        assertEquals(StripStage(), stage)
        show(RIDE_SUMMARY, ride)
        assertEquals(emptyList<String>(), order)

        enter(DashboardMode.SAB_MODE)
        assertEquals(StripStage(IDLE_STRIPS, turn = 1), stage)
        assertEquals(listOf("page", "strip"), order)
    }

    @Test
    fun aPriorInterruptionOpensItsOwnRoom() {
        val claims = listOf(page("call"), page("message", setOf(MESSAGE_PREVIEW)), alert)
        for (claim in claims) runTest {
            engine.stop()
            enter(DashboardMode.HU_MODE)
            recorder.frames.clear()
            start()
            claim(claim)
            enter(DashboardMode.SAB_MODE)
            assertEquals(claim.name, IDLE_STRIPS - claim.hidesIdleStrips, stage.room)
            assertEquals(claim.name, listOf(claim.render(1)), recorder.frames)

            claim(null)
            assertEquals(claim.name, IDLE_STRIPS, stage.room)
        }
    }

    @Test
    fun aPageThatIsOverOpensNothing() = runTest {
        root = page("over", over = true)
        project()
        assertEquals(StripStage(), stage)
    }

    @Test
    fun aCallThatHasEndedOpensNothing() = runTest {
        start()
        claim(CallPageProvider(telecom.currentCall, englishClusterText, telecom, RecordingVolumeSource()))
        enter(DashboardMode.SAB_MODE)
        assertEquals(StripStage(), stage)
    }

    @Test
    fun theHoldIsTheClustersWord() = runTest {
        project()
        // The band writes at once and the engine has yet to hear of anything.
        input.enterMode(DashboardMode.HU_MODE)
        band.show(RIDE_SUMMARY, ride)
        band.settle()
        assertEquals("the cluster has its screen back", emptyList<PopUpFunction?>(), written)

        input.enterMode(DashboardMode.SAB_MODE)
        band.settle()
        assertEquals("another hold, which the engine does not know", emptyList<PopUpFunction?>(), written)

        runCurrent()
        show(RIDE_SUMMARY, ride)
        assertEquals(listOf<PopUpFunction?>(RIDE_SUMMARY), written)
    }

    @Test
    fun losingTheScreenTakesThemAllDownAtOnce() = runTest {
        val answered = mutableListOf<FunctionId>()
        project()
        instruction.value = NavInstruction("Turn right", "Main Street", "200 m", ManeuverType.TURN_RIGHT)
        show(RIDE_SUMMARY, ride)
        show(NOW_PLAYING, song)
        show(MESSAGE_PREVIEW, message)
        show(VOICE_INPUT, PopUpContent("Listening", ColorId.GREY_LIGHT))
        show(CALL, PopUpContent("Leo", ColorId.GREY_LIGHT)) { answered.add(it.functionId) }
        assertEquals(CALL, written.last())
        recorder.shownPopUps.clear()

        enter(DashboardMode.HU_MODE)
        assertEquals(emptySet<PopUpFunction>(), stage.room)
        assertTrue("nothing but the call: $written", written.all { it == CALL })
        assertTrue(band.takePress(HandlebarEvent.ButtonPressed(FunctionId.SELECT)))
        assertEquals(listOf(FunctionId.SELECT), answered)

        band.withdraw(CALL)
        runCurrent()
        assertEquals("nothing was waiting under it", null, written.last())
        assertTrue(written.none { it in IDLE_STRIPS || it == NAVIGATION || it == VOICE_INPUT })
    }

    @Test
    fun losingItAndHavingItBackIsAnotherTurn() = runTest {
        project()
        val first = stage
        input.enterMode(DashboardMode.HU_MODE)
        enter(DashboardMode.SAB_MODE)
        assertEquals(first.room, stage.room)
        assertTrue(stage.turn > first.turn)

        val second = stage
        claim(alert)
        input.enterMode(DashboardMode.HU_MODE)
        enter(DashboardMode.SAB_MODE)
        assertEquals("the alert is still up", emptySet<PopUpFunction>(), stage.room)
        claim(null)
        assertEquals(second.room, stage.room)
        assertTrue(stage.turn > second.turn)
    }

    @Test
    fun changingPagesIsTheSameTurn() = runTest {
        project()
        val turn = stage.turn
        val seen = mutableListOf<StripStage>()
        backgroundScope.launch { engine.stripStage.collect { seen += it } }
        runCurrent()
        claim(page("music", setOf(NOW_PLAYING)))
        claim(page("messages", setOf(MESSAGE_PREVIEW)))
        claim(page("ride", setOf(RIDE_SUMMARY)))
        val before = seen.size
        claim(page("ride actions", setOf(RIDE_SUMMARY)))
        assertEquals("the same room", before, seen.size)
        claim(null)

        assertEquals(
            listOf(emptySet(), setOf(NOW_PLAYING), setOf(MESSAGE_PREVIEW), setOf(RIDE_SUMMARY), emptySet()),
            seen.map { IDLE_STRIPS - it.room }
        )
        assertEquals(setOf(turn), seen.map { it.turn }.toSet())
    }

    @Test
    fun aPageTakesDownTheStripItHides() = runTest {
        project()
        show(RIDE_SUMMARY, ride)
        show(NOW_PLAYING, song)
        claim(page("music", setOf(NOW_PLAYING)))
        assertEquals(listOf<PopUpFunction?>(RIDE_SUMMARY, NOW_PLAYING, RIDE_SUMMARY), written)
    }

    @Test
    fun anAlertGoesOutBeforeTheStripGoes() = runTest {
        project()
        show(RIDE_SUMMARY, ride)
        claim(alert)
        assertEquals(listOf("page", "clear"), order.takeLast(2))
    }

    @Test
    fun thePhoneShowsOnlyIdleStrips() = runTest {
        fun shown() = (mirror.state.value as MirrorState.Projecting).strip
        project()
        show(RIDE_SUMMARY, ride)
        assertEquals(MirrorStrip(ride.text, RIDE_SUMMARY), shown())
        instruction.value = NavInstruction("Turn right", "Main Street", "200 m", ManeuverType.TURN_RIGHT)
        runCurrent()
        assertEquals(NAVIGATION, written.last())
        assertEquals(null, shown())
        instruction.value = null
        runCurrent()
        assertEquals(MirrorStrip(ride.text, RIDE_SUMMARY), shown())

        enter(DashboardMode.HU_MODE)
        assertEquals(MirrorState.ClusterOwnsScreen::class, mirror.state.value::class)
        enter(DashboardMode.SAB_MODE)
        assertEquals(null, shown())
    }

    @Test
    fun theLabFindsTheBandFree() = runTest {
        project()
        val before = stage
        show(RIDE_SUMMARY, ride)
        engine.setSuspended(true)
        assertEquals("cleared by the time it returns", null, written.last())
        assertEquals(emptySet<PopUpFunction>(), stage.room)

        engine.setSuspended(false)
        runCurrent()
        assertEquals(before.room, stage.room)
        assertTrue(stage.turn > before.turn)
        assertEquals("taken down for good", null, written.last())
    }

    @Test
    fun aClosedSessionLeavesNoRoom() = runTest {
        project()
        val before = stage
        engine.stop()
        assertEquals(emptySet<PopUpFunction>(), stage.room)
        assertTrue(stage.turn > before.turn)
    }

    @Test
    fun eachPageHidesItsOwn() = runTest {
        val copy = englishClusterText
        val volume = RecordingVolumeSource()
        val messages = MockMessageSource()
        val sms = MockSmsSender()
        val current = MutableStateFlow<MessageInfo?>(null)
        val linger = MutableStateFlow(2.seconds)
        val replies = MutableStateFlow(emptyList<String>())
        val ana = CallTarget("Ana", "+123456789", PhoneKind.MOBILE)
        val controller = RecordingRideController()
        val playing = MutableStateFlow(MusicState())
        val crash = CrashAlertController(
            alertScope = backgroundScope, smsSender = sms, cuePlayer = NoCuePlayer, clockMillis = { 0 },
            currentSettings = { CrashAlertSettings() }
        )
        val pages = mapOf(
            setOf(MESSAGE_PREVIEW) to listOf(
                MessagePageProvider(current, copy, messages, messages.canReply, volumeSource = volume, replyPageFactory = { root }),
                MessagePromptPageProvider(current, copy, messages, volume) { root },
                MessageReplyPageProvider(MockSpeechRecognizer(), messages, linger, copy, replies, volume),
                MessageMenuPageProvider(MockMessageMenuAccess(), { root }, copy, MutableStateFlow(emptyList()), { root }),
                MessageComposePageProvider(
                    target = ana, recognizer = MockSpeechRecognizer(), smsSender = sms, sentLinger = linger, copy = copy,
                    quickReplies = replies, volumeSource = volume
                ),
                MessageContactSelectPageProvider(
                    seed = DialSeed.Voice, recognizer = MockSpeechRecognizer(), directory = MockContactDirectory(),
                    composePageFactory = { root }, copy = copy, volumeSource = volume
                ),
                QuickMessagePageProvider(
                    contacts = listOf(ana), quickMessages = replies, smsSender = sms, sentLinger = linger, copy = copy,
                    volumeSource = volume
                )
            ),
            setOf(NOW_PLAYING) to listOf(
                MusicPageProvider(playing, copy, volumeControlOn, musicAutoReturnOff, null),
                MusicLoadingPageProvider(playing, copy, volumeControlOn, { root }, { root }, null),
                MusicErrorPageProvider(copy = copy, volumeControl = volumeControlOn, volumeSource = volume, musicManager = null)
            ),
            setOf(RIDE_SUMMARY) to listOf(
                RidePageProvider(
                    controller = controller, settings = MutableStateFlow(RideSettings()), copy = copy,
                    figures = englishRideFigures, volumeSource = volume, actionsPageFactory = { _, _ -> root }
                ),
                RideActionsPageProvider("seg", controller, copy, onDone = {})
            ),
            IDLE_STRIPS to listOf(CrashCountdownPageProvider(crash, englishReadyText)),
            emptySet<PopUpFunction>() to listOf(
                NavigationPageProvider(instruction, copy, RecordingNavigationManager(), volume, navigationStop = null),
                VolumePageProvider(MutableStateFlow(VolumeLevel()), copy, volumeControlOn, volume),
                CallPageProvider(telecom.currentCall, copy, telecom, volume)
            )
        )
        assertEquals("the ones that hide any", 13, pages.filterKeys { it.isNotEmpty() }.values.sumOf { it.size })
        for ((hidden, those) in pages) for (page in those) assertEquals(page.name, hidden, page.hidesIdleStrips)
    }
}
