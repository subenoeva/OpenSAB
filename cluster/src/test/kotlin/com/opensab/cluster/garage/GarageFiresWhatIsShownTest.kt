package com.opensab.cluster.garage

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.HoldDownShortcut
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NoInterruptions
import com.opensab.cluster.PageProvider
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** ▶ opens a door, so it may only fire the action the cluster accepted and is showing. */
@OptIn(ExperimentalCoroutinesApi::class)
class GarageFiresWhatIsShownTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")
    private val gate = GarageAction(id = "gate", name = "Gate", url = "https://ha.local/gate")

    private val actions = MutableStateFlow(listOf(door, gate))
    private val menu = RecordingGarageMenu()
    private val fired = menu.fired
    private val input = FakeInputDispatcher()
    private val recorder = RecordingScreenProjector()

    /** While set, the cluster has the frame but has not answered yet. */
    private var receipt: CompletableDeferred<Unit>? = null
    private val projector = object : ScreenProjector by recorder {
        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            receipt?.await()
            return recorder.updateBaseScreen(frame)
        }
    }

    private val mirror = ProjectionMirror()

    private suspend fun TestScope.openGarage(byHolding: Boolean = false) {
        val garage = menu.page(actions, englishClusterText)
        val home = StubPageProvider("Home", LiveScreenPresets.callStandby(1, "Home", "Ready"))
        BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { if (byHolding) home else garage },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = NoInterruptions,
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            holdDownShortcut = object : HoldDownShortcut {
                override val label = MirrorActionToken.OPEN_GARAGE
                override fun pageFrom(mounted: PageProvider): PageProvider = garage
            },
            routeWriter = englishRouteWriter
        ).start(input, backgroundScope)
        runCurrent()
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        if (byHolding) press(FunctionId.VOLUME_MUTE)
        assertEquals("GarageMenu", (mirror.state.value as MirrorState.Projecting).page.pageName)
    }

    private suspend fun TestScope.press(functionId: FunctionId) {
        input.press(functionId)
        runCurrent()
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = body)

    @Test
    fun `an accepted move fires the new action`() = test {
        openGarage()

        press(FunctionId.NEXT)
        press(FunctionId.SELECT)

        assertEquals(listOf(gate), fired)
    }

    @Test
    fun `a move the cluster rejected fires nothing`() = test {
        openGarage()
        recorder.failWith = ProjectionRejectedException(status = 0x0C)

        press(FunctionId.NEXT)
        press(FunctionId.SELECT)

        assertEquals(emptyList<GarageAction>(), fired)
    }

    /** The rider pressed looking at the door; the gate was painted afterwards. */
    @Test
    fun `a press made before the new action was accepted does not fire it`() = test {
        openGarage()
        val pending = CompletableDeferred<Unit>()
        receipt = pending

        press(FunctionId.NEXT)
        press(FunctionId.SELECT)
        pending.complete(Unit)
        runCurrent()

        assertEquals(emptyList<GarageAction>(), fired)
    }

    /** Were both drawn alike, the engine would take the second door for the one already read. */
    @Test
    fun `a press on one door never opens another with the same name`() = test {
        actions.value = listOf(door.copy(name = "Garage"), gate.copy(name = "Garage"))
        openGarage()
        val onTheFirst = HandlebarEvent.ButtonPressed(FunctionId.SELECT)

        press(FunctionId.NEXT)
        input.deliver(onTheFirst)
        runCurrent()
        assertEquals(emptyList<GarageAction>(), fired)

        press(FunctionId.SELECT)
        assertEquals(listOf("gate"), fired.map { it.id })
    }

    /** The first door goes and the second takes its place in the list: same name, same number. */
    @Test
    fun `a press on a deleted door does not open the one that took its place`() = test {
        val doors = listOf("a", "b", "c").map { door.copy(id = it, name = "Garage") }
        actions.value = doors.take(2)
        openGarage()
        val onTheFirst = HandlebarEvent.ButtonPressed(FunctionId.SELECT)

        actions.value = doors.drop(1)
        input.deliver(onTheFirst)
        runCurrent()
        assertEquals(emptyList<GarageAction>(), fired)

        press(FunctionId.SELECT)
        assertEquals(listOf("b"), fired.map { it.id })
    }

    /** The run began and ended before the page was drawn again, so the frame never changed. */
    @Test
    fun `a second press on the same offer does not send again`() = test {
        openGarage()

        press(FunctionId.SELECT)
        press(FunctionId.SELECT)
        assertEquals(listOf(door), fired)

        press(FunctionId.SELECT)
        assertEquals(listOf(door, door), fired)
    }

    private val edits = listOf<(GarageAction) -> GarageAction>(
        { it.copy(url = "https://ha.local/other") },
        { it.copy(method = GarageHttpMethod.GET) },
        { it.copy(body = "other") }
    )

    /** Same name and id, so nothing on the cluster says the door now does something else. */
    @Test
    fun `a press on a door edited before it is read fires nothing until pressed again`() {
        for (edit in edits) for (byHolding in listOf(false, true)) runTest {
            fired.clear()
            actions.value = listOf(door, gate)
            openGarage(byHolding)
            val case = "${edit(door)}, byHolding=$byHolding"

            input.press(FunctionId.SELECT)
            actions.value = listOf(edit(door), gate)
            runCurrent()
            assertEquals(case, emptyList<GarageAction>(), fired)

            press(FunctionId.SELECT)
            assertEquals(case, listOf(edit(door)), fired)
        }
    }

    /** A door is for the handlebar. The phone still says which one it would open. */
    @Test
    fun `a tap on the phone never fires, however the page was opened`() {
        for (byHolding in listOf(false, true)) test {
            fired.clear()
            openGarage(byHolding)
            val shown = mirror.state.value as MirrorState.Projecting
            val open = shown.page.actions.single { it.functionId == FunctionId.SELECT }
            assertEquals(listOf("Door", "1/2"), shown.page.lines)
            assertEquals(door, menu.shown.value?.action)
            assertEquals(MirrorPurpose.TriggerGarage(menu.shown.value?.reference), open.purpose)
            assertNotNull(open.subject)

            input.injectMirrorPress(FunctionId.SELECT, shown.renderToken)
            runCurrent()
            assertEquals("byHolding=$byHolding", emptyList<GarageAction>(), fired)

            press(FunctionId.SELECT)
            assertEquals("byHolding=$byHolding", listOf(door), fired)
        }
    }

    @Test
    fun `a press older than the edit does not count once the edited door is accepted`() {
        for (edit in edits) for (byHolding in listOf(false, true)) test {
            fired.clear()
            actions.value = listOf(door, gate)
            openGarage(byHolding)
            val before = HandlebarEvent.ButtonPressed(FunctionId.SELECT)

            actions.value = listOf(edit(door), gate)
            input.deliver(before)
            runCurrent()

            assertEquals("${edit(door)}, byHolding=$byHolding", emptyList<GarageAction>(), fired)
        }
    }

    @Test
    fun `an action that replaced the shown one on a rejected redraw is not fired`() = test {
        openGarage()
        recorder.failWith = ProjectionRejectedException(status = 0x0C)

        actions.value = listOf(gate)
        runCurrent()
        press(FunctionId.SELECT)

        assertEquals(emptyList<GarageAction>(), fired)
    }
}
