package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.projection.ScreenProjector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ControlPointExclusiveHoldException
import com.opensab.sab.session.projection.PopUpPriority
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.QueuedPopUp
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerLabSuspendTest {
    private val projector = RecordingScreenProjector()
    private val input = FakeInputDispatcher()
    private val source = object : InterruptSource {
        override val interrupting = MutableStateFlow<PageProvider?>(null)
    }
    private val frame = LiveScreenPresets.music(1, "Music", "Song", "Artist", true)
    private var presses = 0
    private val root = StubPageProvider("root", frame, inputResult = {
        presses++
        NavigationAction.None
    })
    private val popup = QueuedPopUp(
        id = "test", message = "test", icon = IconId.INCOMING_MESSAGE, priority = PopUpPriority.SYSTEM_NOTIFICATION
    )

    private fun manager(page: PageProvider = root) = BaseStateManager(
        projector, RequestIdGenerator(), { page }, VehicleCapabilitiesHolder(),
        ActiveIndicatorsPublisher(projector), ProjectionMirror(), source, null, NoCuePlayer
    )

    @Test
    fun onlyConfirmedIdlePagesAreReadyAndSuspensionDefersInterruptProjection() = runTest {
        val engine = manager()
        engine.start(input, backgroundScope)
        input.assumeSabMode()
        runCurrent()
        assertFalse(engine.isReadyForLab())
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertTrue(engine.isReadyForLab())
        val before = projector.frames.size
        var aborts = 0
        engine.setSuspended(true) { aborts++ }
        engine.invalidate()
        engine.popupManager.post(popup)
        input.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(0, presses)
        assertFalse(engine.popupManager.hasActiveOrPendingWork)
        val call = StubPageProvider("call", frame)
        source.interrupting.value = call
        runCurrent()
        assertEquals(1, aborts)
        assertSame(call, engine.stack.peek())
        assertFalse(engine.isReadyForLab())
        assertEquals(before, projector.frames.size)
        engine.setSuspended(false)
        assertEquals(before + 1, projector.frames.size)
        source.interrupting.value = null
        runCurrent()
        engine.popupManager.post(popup)
        assertFalse(engine.isReadyForLab())
        engine.stop()
    }

    @Test
    fun losingGrantWhileSuspendedPreventsRestorationUntilConfirmedAgain() = runTest {
        val engine = manager()
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        val before = projector.frames.size
        engine.setSuspended(true)
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        engine.setSuspended(false)
        assertFalse(engine.isReadyForLab())
        assertEquals(before, projector.frames.size)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertEquals(before + 1, projector.frames.size)
        engine.stop()
    }

    @Test
    fun lateModalCompletionCannotRearmExpiryAfterSuspension() = runTest {
        val resume = CompletableDeferred<Unit>()
        val delayed = object : ScreenProjector by projector {
            override suspend fun postPopUp(popUp: QueuedPopUp) = projector.postPopUp(popUp).also { resume.await() }
        }
        val manager = PopupManager(
            delayed, {}, VehicleCapabilitiesHolder(), ActiveIndicatorsPublisher(delayed), ProjectionMirror()
        )
        manager.start(backgroundScope)
        val posting = async { manager.post(popup) }
        runCurrent()
        assertTrue(manager.hasActiveOrPendingWork)
        manager.setSuspended(true)
        assertFalse(manager.onInput(FunctionId.SELECT))
        manager.setSuspended(false)
        resume.complete(Unit)
        posting.await()
        advanceTimeBy(popup.duration.inWholeMilliseconds + 1)
        assertEquals(0, projector.dismissCount)
        manager.clear()
        assertFalse(manager.hasActiveOrPendingWork)
    }

    /** The lab took the wire: that is not the cluster running late, and the page comes back after it. */
    @Test
    fun aPageTheLabInterruptedIsNeverShownAsTimedOut() = runTest {
        for (cause in listOf(ProjectionSupersededException("out of date"), ControlPointExclusiveHoldException("lab"))) {
            val recorder = RecordingScreenProjector()
            val answer = CompletableDeferred<Unit>()
            val slow = object : ScreenProjector by recorder {
                override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
                    val accepted = recorder.updateBaseScreen(frame)
                    if (answer.isCompleted) return accepted
                    answer.await()
                    return Result.failure(cause)
                }
            }
            val mirror = ProjectionMirror()
            val deliveries = mutableListOf<MirrorDelivery>()
            backgroundScope.launch {
                mirror.state.collect { state -> (state as? MirrorState.Projecting)?.let { deliveries += it.delivery } }
            }
            val engine = BaseStateManager(
                slow, RequestIdGenerator(), { root }, VehicleCapabilitiesHolder(),
                ActiveIndicatorsPublisher(slow), mirror, source, null, NoCuePlayer
            )
            engine.start(input, backgroundScope)
            input.enterMode(DashboardMode.SAB_MODE)
            runCurrent()
            val suspending = launch { engine.setSuspended(true) }
            runCurrent()
            answer.complete(Unit)
            suspending.join()
            runCurrent()
            assertFalse("$cause: $deliveries", MirrorDelivery.TimedOut in deliveries)

            engine.setSuspended(false)
            runCurrent()
            assertEquals(2, recorder.frames.size)
            assertEquals(MirrorDelivery.Confirmed, deliveries.last())
            engine.stop()
            input.enterMode(DashboardMode.HU_MODE)
        }
    }

    @Test
    fun workingPageBlocksEntry() = runTest {
        val page = object : PageProvider by root, WorkingPage {
            override suspend fun work(): NavigationAction = awaitCancellation()
        }
        val engine = manager(page)
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertFalse(engine.isReadyForLab())
        engine.stop()
    }
}
