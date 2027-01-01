package com.opensab.cluster

import com.opensab.cluster.AnsweringCluster.Answer
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A key held to the object the cluster has shown, on a page whose figures change by themselves. */
@OptIn(ExperimentalCoroutinesApi::class)
class PressNeedsWhatWasSeenTest {

    /** BACK acts on [about], which the frame does not say; [figures] is all it draws. */
    private class RidingPage(var about: String?, private val declares: Boolean = true) :
        PageProvider by StubPageProvider("Riding", LiveScreenPresets.callStandby(0, "Riding", "0")) {

        var figures = 0
        val acted = mutableListOf<String?>()

        override fun render(requestId: Int): ProjectionFrame =
            LiveScreenPresets.callStandby(requestId, "Riding", "$figures")

        override fun mirror(): MirrorPage = mirrorPageOf(
            name,
            render(0),
            listOf(
                MirrorAction(
                    MirrorActionToken.PAUSE,
                    FunctionId.BACK,
                    MirrorSlot.PRIMARY,
                    aliases = setOf(FunctionId.SELECT),
                    subject = about,
                    seenAs = about.takeIf { declares }
                )
            )
        )

        override fun onInput(functionId: FunctionId): NavigationAction {
            acted += about
            return NavigationAction.None
        }
    }

    private class Rig(private val scope: TestScope, root: PageProvider) {
        val cluster = AnsweringCluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting = MutableStateFlow<PageProvider?>(null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter
        )

        suspend fun press(key: FunctionId = FunctionId.BACK) {
            input.press(key)
            scope.runCurrent()
        }

        fun redraw() {
            engine.invalidate()
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.started(root: PageProvider, answer: Answer = Answer.ACCEPT): Rig {
        val rig = Rig(this, root)
        rig.cluster.answer = answer
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    @Test
    fun aPressBeforeTheClusterAcceptsTheObjectIsDropped() = runTest {
        val page = RidingPage("A")
        val rig = started(page, Answer.NONE_YET)
        val early = HandlebarEvent.ButtonPressed(FunctionId.BACK)
        rig.press()
        assertEquals(emptyList<String>(), page.acted)

        rig.cluster.acceptWaiting()
        runCurrent()
        rig.input.deliver(early)
        runCurrent()
        assertEquals("made before the Receipt", emptyList<String>(), page.acted)

        rig.press()
        rig.press(FunctionId.SELECT)
        assertEquals("the alias is held to it too", listOf("A", "A"), page.acted)
    }

    @Test
    fun newFiguresInFlightDoNotStopThePress() = runTest {
        val page = RidingPage("A")
        val rig = started(page)
        rig.cluster.answer = Answer.NONE_YET
        page.figures = 1
        rig.redraw()

        rig.press()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun anotherObjectHasToBeSeenAgain() = runTest {
        val page = RidingPage("A")
        val rig = started(page)
        rig.cluster.answer = Answer.NONE_YET
        page.about = "B"
        rig.redraw()

        rig.press()
        assertEquals(emptyList<String>(), page.acted)

        rig.cluster.acceptOne()
        runCurrent()
        rig.press()
        assertEquals(listOf("B"), page.acted)
    }

    @Test
    fun theFrameBeforeTheObjectDoesNotProveIt() = runTest {
        val page = RidingPage(null)
        val rig = started(page, Answer.NONE_YET)
        page.about = "A"
        rig.redraw()

        rig.cluster.acceptOne()
        runCurrent()
        rig.press()
        assertEquals("it was the frame with nothing to act on", emptyList<String>(), page.acted)

        rig.cluster.acceptOne()
        runCurrent()
        rig.press()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun aNoticeOverThePageAsksForItAgain() = runTest {
        val page = RidingPage("A")
        val rig = started(page)
        rig.engine.popUpBand.show(PopUpFunction.VOICE_INPUT, PopUpContent("Notice", ColorId.GREY_LIGHT))
        runCurrent()
        rig.cluster.answer = Answer.NONE_YET
        rig.engine.popUpBand.withdraw(PopUpFunction.VOICE_INPUT)
        runCurrent()

        rig.press()
        assertEquals(emptyList<String>(), page.acted)

        rig.cluster.acceptWaiting()
        runCurrent()
        rig.press()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun aRejectedFrameDoesNotCount() = runTest {
        val page = RidingPage("A")
        val rig = started(page, Answer.REJECT)
        val written = rig.cluster.written
        rig.press()
        assertEquals(emptyList<String>(), page.acted)
        assertEquals("the lost frame is drawn again", written + 1, rig.cluster.written)

        rig.cluster.answer = Answer.ACCEPT
        rig.press()
        rig.press()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun aScreenLostAndBackAsksForItAgain() = runTest {
        val page = RidingPage("A")
        val rig = started(page)
        rig.input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        rig.cluster.answer = Answer.NONE_YET
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()

        rig.press()
        assertEquals(emptyList<String>(), page.acted)
    }

    @Test
    fun aTouchOnThePhoneGoesByItsDrawing() = runTest {
        val page = RidingPage("A")
        val rig = started(page, Answer.NONE_YET)
        val drawn = (rig.mirror.state.value as MirrorState.Projecting).renderToken

        rig.input.injectMirrorPress(FunctionId.BACK, drawn)
        runCurrent()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun aPageWithoutItIsNotAffected() = runTest {
        val page = RidingPage("A", declares = false)
        val rig = started(page, Answer.NONE_YET)
        rig.press()
        assertEquals(listOf("A"), page.acted)
    }

    @Test
    fun theObjectIsNotWrittenToTheLog() {
        val action = MirrorAction(MirrorActionToken.PAUSE, FunctionId.BACK, MirrorSlot.PRIMARY, seenAs = "secret")
        assertFalse("secret" in action.toString())
    }
}
