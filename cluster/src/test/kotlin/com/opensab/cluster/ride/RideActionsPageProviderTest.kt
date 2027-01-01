package com.opensab.cluster.ride

import com.opensab.cluster.AnsweringCluster
import com.opensab.cluster.AnsweringCluster.Answer
import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.InterruptSource
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideActionsPageProviderTest {

    private val recording = LiveRide("seg", startMillis = 0L, distanceMeters = 0.0, status = LiveRideStatus.RECORDING)
    private val controller = RecordingRideController(recording)
    private val notices = mutableListOf<RideNotice>()

    private fun page(controller: RideController = this.controller, segmentId: String = "seg") =
        RideActionsPageProvider(segmentId, controller, englishClusterText, onDone = { notices += it })

    private fun PageProvider.press(vararg keys: FunctionId): NavigationAction = keys.map(::onInput).last()

    @Test
    fun bothRowsAreDrawnAndTheCursorStopsAtTheEnds() = runTest {
        val page = page()
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { page.cues.collect { cues += it } }
        runCurrent()

        fun drawn() = (page.render(1) as ProjectionFrame.MenuScreen).let { listOf(it.headerText, it.contentTextLine1, it.contentTextLine2) to it.contentIconId }
        assertEquals(listOf("Ride", "Mark spot", "") to IconId.FAVORITE_PLACE, drawn())
        page.press(FunctionId.NEXT)
        assertEquals(listOf("Ride", "End & save ride", "") to IconId.DA_FLAG_END, drawn())
        page.press(FunctionId.VOLUME_DOWN, FunctionId.VOLUME_UP)
        runCurrent()
        assertEquals(listOf(Cue.MOVE, Cue.EDGE, Cue.MOVE), cues)
        assertEquals(NavigationAction.Pop, page.press(FunctionId.BACK))
        assertEquals(NavigationAction.Reset, page.press(FunctionId.MENU))
        assertEquals(emptyList<String>(), controller.calls)
    }

    @Test
    fun aSpotThatIsMarkedIsToldByThePageUnderneath() {
        assertEquals(NavigationAction.Pop, page().press(FunctionId.SELECT))
        assertEquals(listOf("markSpot"), controller.calls)
        assertEquals(listOf(RideNotice.SPOT_MARKED), notices)
    }

    @Test
    fun aSpotWithoutAFixStaysOnThePage() = runTest {
        controller.accepts = false
        val page = page()
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { page.cues.collect { cues += it } }
        runCurrent()

        assertEquals(NavigationAction.Invalidate, page.press(FunctionId.SELECT))
        runCurrent()
        assertEquals(emptyList<RideNotice>(), notices)
        assertEquals(listOf(Cue.FAILURE), cues)
    }

    @Test
    fun endingSaysWhetherThereWasSomethingToSave() {
        assertEquals(NavigationAction.Pop, page().press(FunctionId.NEXT, FunctionId.SELECT))
        controller.accepts = false
        assertEquals(NavigationAction.Pop, page().press(FunctionId.NEXT, FunctionId.SELECT))
        assertEquals(listOf("endAndSave", "endAndSave"), controller.calls)
        assertEquals(listOf(RideNotice.RIDE_ENDED, RideNotice.NOTHING_TO_SAVE), notices)
    }

    @Test
    fun aRideClosedByTheBatteryLeavesTheMenu() = runTest {
        val left = backgroundScope.async { page().work() }
        runCurrent()
        controller.live.value = recording.copy(distanceMeters = 10.0)
        runCurrent()
        assertFalse("the same ride going on", left.isCompleted)

        controller.live.value = null
        runCurrent()
        assertEquals(NavigationAction.Pop, left.getCompleted())
        assertEquals(emptyList<String>(), controller.calls)
    }

    @Test
    fun aPageMountedForAClosedRideLeavesAtOnce() = runTest {
        controller.live.value = null
        val left = backgroundScope.async { page().work() }
        runCurrent()
        assertEquals(NavigationAction.Pop, left.getCompleted())
    }

    @Test
    fun anotherRideIsNeitherMarkedNorEnded() {
        controller.live.value = recording.copy(segmentId = "seg1")
        assertEquals(NavigationAction.Pop, page().press(FunctionId.SELECT))
        assertEquals(NavigationAction.Pop, page().press(FunctionId.NEXT, FunctionId.SELECT))
        assertEquals(emptyList<String>(), controller.calls)
        assertEquals(emptyList<RideNotice>(), notices)
    }

    // --- With the real engine ---------------------------------------------------------------

    private inner class Rig(private val scope: TestScope, controller: RideController) {
        val cluster = AnsweringCluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val cues = MockCuePlayer()
        private val ride = RidePageProvider(
            controller, MutableStateFlow(RideSettings()), englishClusterText, englishRideFigures, volumeSource = null,
            actionsPageFactory = { segmentId, onDone -> RideActionsPageProvider(segmentId, controller, englishClusterText, onDone) },
            nowMillis = { 0L }
        )
        private val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = {
                StubPageProvider("root", LiveScreenPresets.callStandby(1, "Root", "Root"), inputResult = { NavigationAction.Next(ride) })
            },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting = MutableStateFlow<PageProvider?>(null)
            },
            pageVoice = null,
            cuePlayer = cues,
            routeWriter = englishRouteWriter
        )

        val shown: String get() = (mirror.state.value as MirrorState.Projecting).page.pageName

        /** Up to the ride page, one above the root. */
        suspend fun openRide() {
            engine.start(input, scope.backgroundScope)
            scope.runCurrent()
            input.enterMode(DashboardMode.SAB_MODE)
            scope.runCurrent()
            press(FunctionId.SELECT)
            assertEquals("RidePage", shown)
        }

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                input.press(key)
                scope.runCurrent()
            }
        }
    }

    @Test
    fun aDoublePressOnTheWayInDoesNotRunTheRow() = runTest {
        val rig = Rig(this, controller)
        rig.openRide()
        rig.cluster.answer = Answer.NONE_YET
        rig.press(FunctionId.SELECT, FunctionId.SELECT)
        assertEquals("RideActions", rig.shown)
        assertEquals(emptyList<String>(), controller.calls)

        rig.cluster.acceptWaiting()
        runCurrent()
        rig.press(FunctionId.SELECT)
        assertEquals(listOf("markSpot"), controller.calls)
    }

    /** Ending the ride also ends what the page waits for, and that asks to leave as well. */
    @Test
    fun endingLeavesOnePageAndNotTwo() = runTest {
        val recorder = RideRecorderRig(this)
        recorder.connect()
        runCurrent()
        val rig = Rig(this, recorder.controller)
        rig.openRide()
        rig.press(FunctionId.SELECT, FunctionId.NEXT)
        rig.press(FunctionId.SELECT)
        assertEquals(listOf("endAndSave"), recorder.calls)
        assertEquals("RidePage", rig.shown)
    }

    @Test
    fun endingFromTheMenuLetsGoOfTheSensors() = runTest {
        val recorder = RideRecorderRig(this)
        recorder.connect()
        runCurrent()
        assertEquals(1 to 1, recorder.positionsActive to recorder.pressureActive)

        page(recorder.controller, recorder.controller.live.value!!.segmentId).press(FunctionId.NEXT, FunctionId.SELECT)
        runCurrent()
        assertEquals(0 to 0, recorder.positionsActive to recorder.pressureActive)
    }

    @Test
    fun pausingFromThePageLetsGoOfTheSensors() = runTest {
        val recorder = RideRecorderRig(this)
        recorder.connect()
        runCurrent()
        val rig = Rig(this, recorder.controller)
        rig.openRide()
        rig.press(FunctionId.BACK)
        assertEquals(listOf("pause"), recorder.calls)
        assertEquals(0 to 0, recorder.positionsActive to recorder.pressureActive)
    }
}
