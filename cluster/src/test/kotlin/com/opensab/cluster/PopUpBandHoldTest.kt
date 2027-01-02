package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What uncovering the page does when the cluster takes its screen back at that very moment. */
@OptIn(ExperimentalCoroutinesApi::class)
class PopUpBandHoldTest {

    private val recorder = RecordingScreenProjector()

    /** Set to hold the removal: it is written and gets no answer until this is completed. */
    private var removal: CompletableDeferred<Unit>? = null
    private val projector = object : ScreenProjector by recorder {
        override suspend fun clearPopUp(): Result<Receipt> = recorder.clearPopUp().also { removal?.await() }
    }
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val root = StubPageProvider("root", LiveScreenPresets.idle(0))
    private val engine = BaseStateManager(
        screenProjector = projector,
        requestIdGenerator = RequestIdGenerator(),
        rootPageFactory = { root },
        capabilities = VehicleCapabilitiesHolder(),
        activeIndicators = ActiveIndicatorsPublisher(projector),
        projectionMirror = mirror,
        interruptSource = object : InterruptSource {
            override val interrupting = MutableStateFlow<PageProvider?>(null)
        },
        pageVoice = null,
        cuePlayer = NoCuePlayer
    )

    private val popUp get() = (mirror.state.value as? MirrorState.Projecting)?.popUp

    /** Projecting, with the page under the voice. Returns how many pages had been written by then. */
    private suspend fun TestScope.coverThePage(): Int {
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        engine.popUpBand.show(PopUpFunction.VOICE_INPUT, PopUpContent("Listening", ColorId.GREY_LIGHT))
        runCurrent()
        assertNotNull(popUp)
        return recorder.frames.size
    }

    @Test
    fun uncoveringWithoutTheScreenWritesNoPage() = runTest {
        val written = coverThePage()
        val answer = CompletableDeferred<Unit>().also { removal = it }
        engine.popUpBand.withdraw(PopUpFunction.VOICE_INPUT)
        runCurrent()
        assertNotNull("covered until the removal is answered", engine.popUpBand.covering)
        // Both before anybody gets to run, and in this order: the band uncovers the page first.
        answer.complete(Unit)
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        assertNull(engine.popUpBand.covering)
        assertEquals("no page without the screen", written, recorder.frames.size)
        assertEquals(MirrorState.ClusterOwnsScreen::class, mirror.state.value::class)

        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertEquals("once, now that there is one", written + 1, recorder.frames.size)
        assertNull(popUp)
    }

    @Test
    fun uncoveringWithTheScreenWritesThePage() = runTest {
        val written = coverThePage()
        engine.popUpBand.withdraw(PopUpFunction.VOICE_INPUT)
        runCurrent()
        assertEquals(written + 1, recorder.frames.size)
        assertNull(popUp)
    }
}
