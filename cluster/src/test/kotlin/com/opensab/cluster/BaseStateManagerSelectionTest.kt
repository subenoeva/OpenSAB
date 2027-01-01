package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Direct selection from the phone, through the same engine and the same cursor as the handlebar. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerSelectionTest {

    private val projector = RecordingScreenProjector()
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val cues = MockCuePlayer()

    private val root = RootMenuPageProvider(
        navigationStop = null,
        entries = allRootMenuEntries(),
        pageFactory = { StubPageProvider(name = "opened", frame = LiveScreenPresets.music(0, "Music", "a", "b", true)) },
        copy = englishClusterText,
        musicState = null,
        navInstruction = null,
        activeCall = null,
        currentWeather = null,
        currentMessage = null,
        musicLoadingPageFactory = null,
        messageMenuPageFactory = null,
        routeWriter = englishRouteWriter
    )

    private val engine = BaseStateManager(
        screenProjector = projector,
        requestIdGenerator = RequestIdGenerator(),
        capabilities = VehicleCapabilitiesHolder(),
        activeIndicators = ActiveIndicatorsPublisher(projector),
        projectionMirror = mirror,
        cuePlayer = cues,
        rootPageFactory = { root },
        interruptSource = NoInterruptions,
        pageVoice = null,
        routeWriter = englishRouteWriter
    )

    private suspend fun TestScope.startProjecting() {
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
    }

    private fun projecting() = mirror.state.value as MirrorState.Projecting

    private suspend fun TestScope.select(index: Int, token: Long = projecting().renderToken) {
        input.injectMirrorSelection(index, token)
        runCurrent()
    }

    @Test
    fun `a selection four entries away is a single frame`() = runTest {
        startProjecting()
        val before = projector.frames.size

        select(4)

        assertEquals(RootMenuItem.MUSIC, root.selectedItem)
        assertEquals(before + 1, projector.frames.size)
        assertEquals("Music", (projector.frames.last() as ProjectionFrame.MenuScreen).headerText)
        assertEquals(listOf(Cue.MOVE), cues.played)
    }

    @Test
    fun `a selection never opens the entry`() = runTest {
        startProjecting()

        select(4)

        assertEquals(listOf("RootMenu"), projecting().trail)
    }

    @Test
    fun `selecting the entry already under the cursor writes nothing`() = runTest {
        startProjecting()
        val before = projector.frames.size

        select(0)

        assertEquals(before, projector.frames.size)
    }

    @Test
    fun `an index outside the list is ignored`() = runTest {
        startProjecting()
        val before = projector.frames.size

        select(-1)
        select(99)

        assertEquals(before, projector.frames.size)
        assertEquals(0, root.selectionIndex)
    }

    @Test
    fun `the handlebar carries on from where the phone left the cursor`() = runTest {
        startProjecting()

        select(3)
        input.press(FunctionId.NEXT)
        runCurrent()

        assertEquals(RootMenuItem.MUSIC, root.selectedItem)
        assertEquals(4, (projecting().page.content as MirrorContent.Items).selectedIndex)
    }

    @Test
    fun `a selection made on a frame the handlebar already replaced selects what it was made on`() = runTest {
        startProjecting()
        val seen = projecting().renderToken
        input.press(FunctionId.NEXT)
        runCurrent()

        select(4, token = seen)

        assertEquals(RootMenuItem.MUSIC, root.selectedItem)
    }

    @Test
    fun `a selection queued behind a page change does not reach the new page`() = runTest {
        startProjecting()
        val seen = projecting().renderToken

        input.press(FunctionId.SELECT)
        input.injectMirrorSelection(4, seen)
        runCurrent()

        assertEquals("opened", projecting().page.pageName)
        assertEquals(0, root.selectionIndex)
    }

    @Test
    fun `a call on the band leaves the selection to the page`() = runTest {
        startProjecting()
        engine.popUpBand.show(PopUpFunction.CALL, PopUpContent("Hi", ColorId.GREY_LIGHT))
        runCurrent()

        select(4)

        assertEquals(RootMenuItem.MUSIC, root.selectedItem)
    }

    @Test
    fun `a selection waiting when a notice comes up is for a list nobody can see`() = runTest {
        startProjecting()
        engine.popUpBand.show(PopUpFunction.VOICE_INPUT, PopUpContent("Hi", ColorId.GREY_LIGHT))
        val seen = projecting().renderToken
        runCurrent()

        select(4, token = seen)

        assertEquals(0, root.selectionIndex)
    }

    @Test
    fun `a selection does nothing while the tachometer owns the screen`() = runTest {
        startProjecting()
        val seen = projecting().renderToken
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        val before = projector.frames.size

        input.injectMirrorSelection(4, seen)
        runCurrent()

        assertEquals(before, projector.frames.size)
        assertEquals(0, root.selectionIndex)
    }
}
