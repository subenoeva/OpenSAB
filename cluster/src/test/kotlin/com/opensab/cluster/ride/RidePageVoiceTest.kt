package com.opensab.cluster.ride

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.InterruptSource
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.PageVoice
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideHalt
import com.opensab.domain.ride.RideHaltCause
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.MockSpeechSynthesizer
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is heard on the ride page, with the real engine and the real voice. */
@OptIn(ExperimentalCoroutinesApi::class)
class RidePageVoiceTest {

    private val recording = LiveRide("seg", startMillis = 0L, distanceMeters = 12_600.0, status = LiveRideStatus.RECORDING)
    private val ended = recording.copy(pausedSinceMillis = 42 * MINUTE)
    private val stopped = RideHalt(RideHaltCause.RIDER, ended)

    private var now = 42 * MINUTE
    private val settings = MutableStateFlow(RideSettings())
    private var verbosity = VoiceVerbosity.STANDARD
    private var readMenusAloud = true

    /** The token and its arguments, so a test reads as what is said. */
    private object Words : SpeechTextResolver {
        override fun resolve(request: SpeechRequest): String =
            if (request.token == SpeechToken.HELP_ONLY) "" else (listOf(request.token.name) + request.args.map(::word)).joinToString(" ")

        override fun help(request: SpeechRequest): String? = request.help?.let { "help $it" }

        private fun word(arg: SpeechArg): String = when (arg) {
            is SpeechArg.Word -> arg.token.name
            is SpeechArg.RouteHeadline -> englishRouteWriter.headline(arg.value)
            is SpeechArg.RouteDetail -> englishRouteWriter.detail(arg.parts)
            is SpeechArg.Quantity -> "${arg.count} ${arg.token}"
            is SpeechArg.Text -> arg.value
            is SpeechArg.Digits -> arg.value
        }
    }

    private inner class Rig(private val scope: TestScope, val controller: RecordingRideController) {
        val synthesizer = MockSpeechSynthesizer()
        val input = FakeInputDispatcher()
        val claims = MutableStateFlow<PageProvider?>(null)

        /** Each cue with the moment it was played. */
        val cues = mutableListOf<Pair<Cue, Long>>()

        /** What the actions page does on SELECT before it leaves. */
        var notice = RideNotice.SPOT_MARKED
        var realActions = false

        private val projector = RecordingScreenProjector()
        private val page = RidePageProvider(
            controller, settings, englishClusterText, englishRideFigures, volumeSource = null,
            actionsPageFactory = { segmentId, onDone ->
                if (realActions) RideActionsPageProvider(segmentId, controller, englishClusterText, onDone) else StubPageProvider("actions", LiveScreenPresets.idle(1), inputResult = {
                    onDone(notice)
                    NavigationAction.Pop
                })
            },
            nowMillis = { now }
        )
        private val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { page },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = object : InterruptSource {
                override val interrupting = claims
            },
            pageVoice = PageVoice(
                resolver = Words,
                synthesizer = synthesizer,
                audioFocus = RecordingAudioFocus(),
                verbosity = { verbosity },
                readMenusAloud = { readMenusAloud },
                sessionScope = scope.backgroundScope,
                inCall = flowOf(false)
            ),
            cuePlayer = object : CuePlayer {
                override fun play(cue: Cue) {
                    cues += cue to scope.testScheduler.currentTime
                }
            },
            routeWriter = englishRouteWriter
        )

        suspend fun start() {
            engine.start(input, scope.backgroundScope)
            scope.runCurrent()
            input.enterMode(DashboardMode.SAB_MODE)
            scope.runCurrent()
        }

        val said get() = synthesizer.utterances.map { it.text }
        val outcomes get() = cues.map { it.first }.filter { it == Cue.SUCCESS || it == Cue.FAILURE }

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                input.press(key)
                scope.runCurrent()
            }
        }

        fun interrupt() {
            claims.value = StubPageProvider("call", LiveScreenPresets.idle(1))
            scope.runCurrent()
        }

        fun hangUp() {
            claims.value = null
            scope.runCurrent()
        }

        fun forget() {
            synthesizer.utterances.clear()
            cues.clear()
        }
    }

    private suspend fun TestScope.riding(controller: RecordingRideController = RecordingRideController(recording)): Rig =
        Rig(this, controller).also { it.start() }

    /** A stopped ride whose next one has been asked for and has not opened. */
    private suspend fun TestScope.starting(): Rig = riding(RecordingRideController(halted = stopped)).also {
        it.forget()
        it.press(FunctionId.BACK)
        assertEquals(listOf("startNew"), it.controller.calls)
        assertEquals("nothing is promised yet", emptyList<String>() to emptyList<Cue>(), it.said to it.outcomes)
    }

    private val opened = recording.copy(segmentId = "new", distanceMeters = 0.0, status = LiveRideStatus.WAITING_FOR_FIX, startMillis = 42 * MINUTE)

    // --- The summary ------------------------------------------------------------------------

    @Test
    fun theSummaryIsSaidOnceOnEnteringAndAgainOnlyWhenAsked() = runTest {
        val rig = riding()
        val summary = "RIDE_SUMMARY RIDE_RECORDING 13 KILOMETERS 42 MINUTES"
        assertEquals(listOf(summary), rig.said)

        rig.interrupt()
        rig.hangUp()
        assertEquals("a call does not start it over", listOf(summary), rig.said)

        rig.press(FunctionId.PREVIOUS, FunctionId.NEXT)
        assertEquals(List(3) { summary }, rig.said)
    }

    @Test
    fun fromAnHourOnTheSummarySaysHours() = runTest {
        val rig = riding()
        rig.forget()
        now = 59 * MINUTE
        rig.press(FunctionId.NEXT)
        now = 60 * MINUTE
        rig.press(FunctionId.NEXT)
        now = 125 * MINUTE
        settings.value = RideSettings(distanceUnit = RideDistanceUnit.MILES)
        rig.press(FunctionId.NEXT)
        assertEquals(
            listOf(
                "RIDE_SUMMARY RIDE_RECORDING 13 KILOMETERS 59 MINUTES",
                "RIDE_SUMMARY_HOURS RIDE_RECORDING 13 KILOMETERS 1 HOURS 0 MINUTES",
                "RIDE_SUMMARY_HOURS RIDE_RECORDING 8 MILES 2 HOURS 5 MINUTES"
            ),
            rig.said
        )
    }

    @Test
    fun theSummaryStartsWithHowTheRideIs() = runTest {
        val cases = listOf(
            RecordingRideController(ended.copy(status = LiveRideStatus.PAUSED)) to "RIDE_SUMMARY RIDE_PAUSED 13 KILOMETERS 42 MINUTES",
            RecordingRideController(recording.copy(status = LiveRideStatus.GNSS_OFF)) to "RIDE_SUMMARY RIDE_GPS_OFF 13 KILOMETERS 42 MINUTES",
            RecordingRideController(recording.copy(status = LiveRideStatus.LOCATION_NEEDS_APP)) to "RIDE_SUMMARY RIDE_NEEDS_APP 13 KILOMETERS 42 MINUTES",
            RecordingRideController() to "RIDE_SUMMARY RIDE_WAITING_GPS 0 KILOMETERS 0 MINUTES",
            RecordingRideController(halted = stopped) to "RIDE_SUMMARY RIDE_STOPPED 13 KILOMETERS 42 MINUTES",
            RecordingRideController(halted = RideHalt(RideHaltCause.LOG_OFF, null)) to "RIDE_STOPPED"
        )
        for ((controller, summary) in cases) assertEquals(listOf(summary), riding(controller).said)
    }

    // --- BACK -------------------------------------------------------------------------------

    @Test
    fun pausingSaysTheSummaryAndARefusalOnlyBeeps() = runTest {
        val rig = riding()
        rig.forget()
        rig.press(FunctionId.BACK)
        assertEquals(1, rig.said.size)
        assertEquals(emptyList<Cue>(), rig.outcomes)

        rig.controller.accepts = false
        rig.press(FunctionId.BACK)
        assertEquals(1, rig.said.size)
        assertEquals(listOf(Cue.FAILURE), rig.outcomes)
    }

    /** The real one closes the ride instead of resuming it when the battery is critical. */
    @Test
    fun aRideTheBatteryClosesOnResumingSaysHowItEnded() = runTest {
        val controller = RecordingRideController(ended.copy(status = LiveRideStatus.PAUSED)).apply {
            accepts = false
            onResume = {
                halted.value = RideHalt(RideHaltCause.LOW_BATTERY, ended)
                live.value = null
            }
        }
        val rig = riding(controller)
        rig.forget()
        rig.press(FunctionId.BACK)
        assertEquals(listOf("RIDE_SUMMARY RIDE_STOPPED 13 KILOMETERS 42 MINUTES"), rig.said)
        assertEquals(listOf(Cue.FAILURE), rig.outcomes)
    }

    @Test
    fun aStartThatIsRefusedBeeps() = runTest {
        val controller = RecordingRideController(halted = stopped).apply { startsAs = null }
        val rig = riding(controller)
        rig.forget()
        rig.press(FunctionId.BACK)
        assertEquals(emptyList<String>() to listOf(Cue.FAILURE), rig.said to rig.outcomes)
    }

    // --- A start that was accepted ----------------------------------------------------------

    @Test
    fun aStartedRideIsAnnouncedWhenItOpens() = runTest {
        val rig = starting()
        rig.controller.live.value = opened
        runCurrent()
        rig.controller.live.value = opened.copy(status = LiveRideStatus.RECORDING)
        runCurrent()
        assertEquals(listOf("RIDE_STARTED") to listOf(Cue.SUCCESS), rig.said to rig.outcomes)
    }

    @Test
    fun aStartCancelledBeforeItOpensIsAFailure() = runTest {
        val rig = starting()
        rig.controller.halted.value = RideHalt(RideHaltCause.LOG_OFF, ended)
        runCurrent()
        assertEquals(listOf("RIDE_SUMMARY RIDE_STOPPED 13 KILOMETERS 42 MINUTES") to listOf(Cue.FAILURE), rig.said to rig.outcomes)
    }

    @Test
    fun aRideThatOpenedAndClosedDuringACallSaysHowItEnded() = runTest {
        val rig = starting()
        rig.interrupt()
        rig.controller.live.value = opened
        runCurrent()
        rig.controller.halted.value = RideHalt(RideHaltCause.LOW_BATTERY, opened.copy(distanceMeters = 2_000.0, pausedSinceMillis = 45 * MINUTE))
        rig.controller.live.value = null
        runCurrent()
        assertEquals(emptyList<String>(), rig.said)

        rig.hangUp()
        assertEquals(listOf("RIDE_SUMMARY RIDE_STOPPED 2 KILOMETERS 3 MINUTES"), rig.said)
        assertEquals("the start did not fail", emptyList<Cue>(), rig.outcomes)
    }

    @Test
    fun aRideStillOpenAfterTheCallIsAnnouncedThen() = runTest {
        val rig = starting()
        rig.interrupt()
        rig.controller.live.value = opened
        runCurrent()
        assertEquals(emptyList<String>(), rig.said)

        rig.hangUp()
        assertEquals(listOf("RIDE_STARTED") to listOf(Cue.SUCCESS), rig.said to rig.outcomes)
    }

    @Test
    fun anotherRideInItsPlaceIsAFailure() = runTest {
        val rig = starting()
        rig.controller.live.value = recording.copy(segmentId = "other")
        runCurrent()
        assertEquals(listOf("RIDE_SUMMARY RIDE_RECORDING 13 KILOMETERS 42 MINUTES") to listOf(Cue.FAILURE), rig.said to rig.outcomes)
    }

    // --- What the actions page did ----------------------------------------------------------

    @Test
    fun eachNoticeIsHeardAfterTheOneOfLeavingAlsoWithQuietMenus() = runTest {
        readMenusAloud = false
        for ((notice, heard) in listOf(
            RideNotice.SPOT_MARKED to ("RIDE_SPOT_MARKED" to Cue.SUCCESS),
            RideNotice.RIDE_ENDED to ("RIDE_ENDED" to Cue.SUCCESS),
            RideNotice.NOTHING_TO_SAVE to ("RIDE_NOTHING_TO_SAVE" to Cue.FAILURE)
        )) {
            val rig = riding()
            assertEquals("the summary is no menu", 1, rig.said.size)
            rig.notice = notice
            rig.press(FunctionId.SELECT)
            rig.forget()
            val left = testScheduler.currentTime
            rig.press(FunctionId.SELECT)
            advanceTimeBy(1_000)

            assertEquals(listOf(heard.first), rig.said)
            assertEquals(listOf(Cue.LEAVE to left, heard.second to left + 120), rig.cues)
        }
    }

    @Test
    fun theMissingGpsIsHeardWithQuietMenus() = runTest {
        for (aloud in listOf(true, false)) {
            readMenusAloud = aloud
            val rig = riding()
            rig.realActions = true
            rig.controller.accepts = false
            rig.forget()
            rig.press(FunctionId.SELECT, FunctionId.SELECT)
            val rows = if (aloud) listOf("MENU_TITLE MENU_RIDE", "RIDE_MENU_MARK") else emptyList()
            assertEquals(rows + "RIDE_SPOT_NO_GPS", rig.said)
        }
    }

    @Test
    fun aStartIsHeardWithQuietMenus() = runTest {
        readMenusAloud = false
        val rig = starting()
        rig.controller.live.value = opened
        runCurrent()
        assertEquals(listOf("RIDE_STARTED"), rig.said)
    }

    @Test
    fun aNoticeIsNotCutByTheHelp() = runTest {
        verbosity = VoiceVerbosity.ADVANCED
        val rig = Rig(this, RecordingRideController(recording))
        rig.synthesizer.speaksUntilStopped = true
        rig.start()
        assertEquals("the help is still owed", 1, rig.said.size)
        rig.press(FunctionId.SELECT)
        rig.forget()
        val cuts = rig.synthesizer.stopCalls
        rig.press(FunctionId.SELECT)
        assertEquals(listOf("RIDE_SPOT_MARKED"), rig.said)
        assertEquals(cuts, rig.synthesizer.stopCalls)
    }

    @Test
    fun theHelpFollowsTheRide() = runTest {
        verbosity = VoiceVerbosity.ADVANCED
        val cases = listOf(
            RecordingRideController(recording) to "help RIDE_RECORDING",
            RecordingRideController(ended.copy(status = LiveRideStatus.PAUSED)) to "help RIDE_PAUSED",
            RecordingRideController(halted = stopped) to "help RIDE_STOPPED"
        )
        for ((controller, help) in cases) assertEquals(help, riding(controller).said.last())
        assertTrue(riding(RecordingRideController()).said.none { it.startsWith("help") })
    }

    @Test
    fun withTheVoiceOffOnlyTheBeepsAreLeft() = runTest {
        verbosity = VoiceVerbosity.NONE
        val rig = starting()
        rig.controller.live.value = opened
        runCurrent()
        assertEquals(emptyList<String>() to listOf(Cue.SUCCESS), rig.said to rig.outcomes)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
