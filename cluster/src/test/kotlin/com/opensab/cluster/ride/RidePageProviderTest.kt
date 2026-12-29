package com.opensab.cluster.ride

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideHalt
import com.opensab.domain.ride.RideHaltCause
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RidePageProviderTest {

    private val recording = LiveRide("seg", startMillis = 0L, distanceMeters = 12_340.0, status = LiveRideStatus.RECORDING)
    private val paused = recording.copy(status = LiveRideStatus.PAUSED, pausedSinceMillis = 42 * MINUTE)
    private val stopped = RideHalt(RideHaltCause.RIDER, recording.copy(pausedSinceMillis = 42 * MINUTE))

    private var now = 42 * MINUTE
    private val settings = MutableStateFlow(RideSettings())
    private val volume = RecordingVolumeSource()
    private val actions = StubPageProvider("actions", ProjectionFrame.RequestSabMode(1))
    private val openedFor = mutableListOf<String>()

    private fun page(controller: RecordingRideController) = RidePageProvider(
        controller, settings, englishClusterText, englishRideFigures, volume,
        actionsPageFactory = { segmentId, _ -> actions.also { openedFor += segmentId } },
        nowMillis = { now }
    )

    private fun PageProvider.frame(requestId: Int = 1) = render(requestId) as ProjectionFrame.LiveScreen
    private fun PageProvider.back(): MirrorAction = mirror().actions.single { it.functionId == FunctionId.BACK }

    /** Lines, what BACK is drawn as and whether SELECT opens the actions. */
    private fun assertDraws(controller: RecordingRideController, line1: String, line2: String, left: IconId?, canOpen: Boolean) {
        val frame = page(controller).frame()
        assertEquals("Ride", frame.headerText)
        assertEquals(line1 to line2, frame.contentTextLine1 to frame.contentTextLine2)
        assertEquals(left, frame.leftActionContentIconId)
        assertEquals(if (canOpen) IconId.LIVE_NEXT else null, frame.rightActionContentIconId)
        assertEquals(if (line2.isEmpty()) IconId.DA_TURN_MYLOCATION else IconId.IC_NONE, frame.contentIconId)
    }

    @Test
    fun aRideBeingRecordedShowsItsFigures() =
        assertDraws(RecordingRideController(recording), "12.3 km · 0:42", "Recording", IconId.LIVE_PAUSE, canOpen = true)

    @Test
    fun aPausedRideKeepsItsFiguresAndOffersToGoOn() {
        now = 90 * MINUTE
        assertDraws(RecordingRideController(paused), "12.3 km · 0:42", "Paused", IconId.LIVE_PLAY, canOpen = true)
    }

    @Test
    fun aRideThatCannotRecordSaysWhy() {
        for ((status, line) in listOf(
            LiveRideStatus.WAITING_FOR_FIX to "Waiting GPS",
            LiveRideStatus.GNSS_OFF to "GPS off",
            LiveRideStatus.LOCATION_NEEDS_APP to "Open the app"
        )) {
            val controller = RecordingRideController(recording.copy(status = status, distanceMeters = 0.0))
            assertDraws(controller, "0.0 km · 0:42", line, IconId.LIVE_PAUSE, canOpen = true)
        }
    }

    @Test
    fun aRideAboutToStartHasNothingToPress() =
        assertDraws(RecordingRideController(), "0.0 km · 0:00", "Waiting GPS", left = null, canOpen = false)

    @Test
    fun aStoppedRideShowsWhatItEndedWith() {
        now = 90 * MINUTE
        assertDraws(RecordingRideController(halted = stopped), "12.3 km · 0:42", "Stopped", IconId.LIVE_PLAY, canOpen = false)
        assertDraws(
            RecordingRideController(halted = RideHalt(RideHaltCause.LOG_OFF, null)), "Stopped", "", IconId.LIVE_PLAY, canOpen = false
        )
    }

    @Test
    fun theRideGoingOnWinsOverTheOneThatStopped() =
        assertDraws(RecordingRideController(recording, stopped), "12.3 km · 0:42", "Recording", IconId.LIVE_PAUSE, canOpen = true)

    @Test
    fun theDistanceFollowsTheRidersUnit() {
        settings.value = RideSettings(distanceUnit = RideDistanceUnit.MILES)
        assertEquals("7.7 mi · 0:42", page(RecordingRideController(recording)).frame().contentTextLine1)
    }

    @Test
    fun backPausesResumesOrStarts() {
        val cases = listOf(
            RecordingRideController(recording) to listOf("pause"),
            RecordingRideController(paused) to listOf("resume"),
            RecordingRideController(halted = stopped) to listOf("startNew"),
            RecordingRideController() to emptyList()
        )
        for ((controller, calls) in cases) {
            page(controller).onInput(FunctionId.BACK)
            assertEquals(calls, controller.calls)
        }
    }

    @Test
    fun onlyTheVolumeKeysMoveTheVolume() {
        val page = page(RecordingRideController(recording))
        assertEquals(NavigationAction.Invalidate, page.onInput(FunctionId.PREVIOUS))
        assertEquals(NavigationAction.Invalidate, page.onInput(FunctionId.NEXT))
        assertEquals(0, volume.totalCalls)

        page.onInput(FunctionId.VOLUME_UP)
        page.onInput(FunctionId.VOLUME_DOWN)
        page.onInput(FunctionId.VOLUME_MUTE)
        assertEquals(listOf(1, 1, 1), listOf(volume.raiseCalls, volume.lowerCalls, volume.muteCalls))
        assertEquals(NavigationAction.Reset, page.onInput(FunctionId.MENU))
    }

    @Test
    fun selectOpensTheActionsOfTheRideOfThatMoment() {
        val controller = RecordingRideController(recording)
        val page = page(controller)
        controller.live.value = recording.copy(segmentId = "seg1")
        assertSame(actions, (page.onInput(FunctionId.SELECT) as NavigationAction.Next).page)
        assertEquals(listOf("seg1"), openedFor)

        controller.live.value = null
        assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))
        controller.halted.value = stopped
        assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))
        assertEquals(1, openedFor.size)
    }

    @Test
    fun backSaysWhatItWouldDoAndToWhichRide() {
        val pause = page(RecordingRideController(recording)).back()
        assertEquals(MirrorActionToken.PAUSE, pause.token)
        assertEquals(RideKeySubject("seg", RideIntent.PAUSE), pause.subject)
        assertEquals("seg", pause.seenAs)
        assertFalse(pause.commits)

        val resume = page(RecordingRideController(paused)).back()
        assertEquals(MirrorActionToken.PLAY, resume.token)
        assertEquals(RideKeySubject("seg", RideIntent.RESUME), resume.subject)
        assertEquals("seg", resume.seenAs)
        assertFalse(resume.commits)

        val start = page(RecordingRideController(halted = stopped)).back()
        assertEquals(MirrorActionToken.PLAY, start.token)
        assertEquals(RideKeySubject("seg", RideIntent.START), start.subject)
        assertNull(start.seenAs)
        assertTrue(start.commits)

        val starting = page(RecordingRideController()).back()
        assertFalse(starting.enabled)
        assertNull(starting.seenAs)
    }

    // --- When it is drawn again -------------------------------------------------------------

    private fun TestScope.redraws(page: RidePageProvider): List<Unit> {
        val drawn = mutableListOf<Unit>()
        backgroundScope.launch {
            page.invalidations.collect {
                drawn += Unit
                page.render(2)
            }
        }
        runCurrent()
        return drawn
    }

    @Test
    fun tenFixesWithTheSameFiguresDrawNothing() = runTest {
        for (meters in listOf(12_310.0, 124_110.0)) {
            val controller = RecordingRideController(recording.copy(distanceMeters = meters))
            val page = page(controller)
            page.render(1)
            val drawn = redraws(page)
            repeat(10) {
                controller.live.value = recording.copy(distanceMeters = meters + it)
                runCurrent()
            }
            assertEquals(0, drawn.size)
        }
    }

    @Test
    fun fromAHundredOnOnlyAWholeUnitIsDrawn() = runTest {
        val controller = RecordingRideController(recording.copy(distanceMeters = 124_100.0))
        val page = page(controller)
        page.render(1)
        val drawn = redraws(page)
        controller.live.value = recording.copy(distanceMeters = 124_200.0)
        runCurrent()
        assertEquals(0, drawn.size)
        controller.live.value = recording.copy(distanceMeters = 125_100.0)
        runCurrent()
        assertEquals(1, drawn.size)
    }

    @Test
    fun aMinuteThatPassesIsDrawnOnceWithoutAFix() = runTest {
        val page = page(RecordingRideController(recording))
        page.render(1)
        val drawn = redraws(page)
        now = 43 * MINUTE
        advanceTimeBy(5_001)
        assertEquals(1, drawn.size)
        advanceTimeBy(20_000)
        assertEquals(1, drawn.size)
    }

    @Test
    fun aRideClosedBeforeTheFirstCollectionIsDrawn() = runTest {
        val controller = RecordingRideController(recording)
        val page = page(controller)
        page.render(1)
        controller.halted.value = stopped
        controller.live.value = null
        assertEquals(1, redraws(page).size)
    }

    @Test
    fun readingThePageForTheMirrorIsNotDrawingIt() = runTest {
        val controller = RecordingRideController(recording)
        val page = page(controller)
        page.render(1)
        controller.live.value = paused
        page.render(MIRROR_REQUEST_ID)
        page.mirror()
        assertEquals(1, redraws(page).size)
    }

    @Test
    fun turningTheLogOffLeavesThePage() = runTest {
        val page = page(RecordingRideController(recording))
        val left = backgroundScope.async { page.work() }
        runCurrent()
        assertFalse(left.isCompleted)
        settings.value = RideSettings(enabled = false)
        runCurrent()
        assertEquals(NavigationAction.Reset, left.getCompleted())
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
