package com.opensab.cluster.garage

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.Cue
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GarageMenuPageProviderTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")
    private val gate = GarageAction(id = "gate", name = "Gate", url = "https://ha.local/gate")

    private val actions = MutableStateFlow(listOf(door, gate))
    private val menu = RecordingGarageMenu()
    private val fired = menu.fired
    private val page = menu.page(actions, englishClusterText)

    private fun frame() = page.render(1) as ProjectionFrame.MenuScreen

    @Test
    fun `the arrows walk the actions in the rider's order and stop at the ends`() {
        assertEquals("Garage", frame().headerText)
        assertEquals("Door", frame().contentTextLine1)
        assertEquals(IconId.IC_NONE, frame().upActionIconId)
        assertEquals(IconId.MENU_ARROW_DOWN, frame().downActionIconId)

        repeat(3) { page.onInput(FunctionId.NEXT) }
        assertEquals("Gate", frame().contentTextLine1)
        assertEquals(IconId.IC_NONE, frame().downActionIconId)

        page.onInput(FunctionId.PREVIOUS)
        assertEquals("Door", frame().contentTextLine1)
    }

    @Test
    fun `moving fires nothing and select fires the one on screen`() {
        page.onInput(FunctionId.NEXT)
        assertTrue(fired.isEmpty())
        frame()

        assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))

        assertEquals(listOf(gate), fired)
    }

    /** Settings change on another thread: here, right after the engine let the press through. */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test
    fun `a door deleted while the press is handled does not open the next one`() {
        var armed = false
        val changing = object : StateFlow<List<GarageAction>> by actions {
            override val value: List<GarageAction>
                get() {
                    if (armed) actions.value = listOf(gate)
                    return actions.value
                }
        }
        val page = menu.page(changing, englishClusterText)
        page.render(1)

        armed = true
        page.onInput(FunctionId.SELECT)

        assertEquals(emptyList<GarageAction>(), fired)
    }

    @Test
    fun `a door that is no longer as it was drawn is not fired and the page is drawn again`() {
        for (now in listOf(
            listOf(door.copy(url = "https://ha.local/other"), gate),
            listOf(door.copy(method = GarageHttpMethod.GET), gate),
            listOf(door.copy(body = "other"), gate),
            listOf(gate),
            emptyList()
        )) {
            actions.value = listOf(door, gate)
            frame()

            actions.value = now

            assertEquals("$now", NavigationAction.Invalidate, page.onInput(FunctionId.SELECT))
            assertEquals("$now", emptyList<GarageAction>(), fired)
        }
    }

    @Test
    fun `the state of the run is on the second line and never next to an icon`() {
        for ((status, text) in listOf(
            GarageStatus.SENDING to "Sending...",
            GarageStatus.DONE to "Done",
            GarageStatus.INVALID to "Failed",
            GarageStatus.NOT_SENT to "Failed",
            GarageStatus.REFUSED to "Failed",
            GarageStatus.UNCERTAIN to "Check the door"
        )) {
            menu.put(gate, status)

            assertEquals("Gate", frame().contentTextLine1)
            assertEquals(text, frame().contentTextLine2)
            assertEquals(IconId.IC_NONE, frame().contentIconId)
        }
    }

    /** The result belongs to one action: the page cannot wander off it while it is up. */
    @Test
    fun `while a run is up the cursor is held and select is dead`() {
        menu.put(door, GarageStatus.SENDING)

        page.onInput(FunctionId.NEXT)
        page.onInput(FunctionId.SELECT)

        assertTrue(fired.isEmpty())
        assertEquals(IconId.IC_NONE, frame().rightActionIconId)
        assertEquals(IconId.IC_NONE, frame().downActionIconId)
        assertFalse(page.mirror().actions.single { it.functionId == FunctionId.SELECT }.enabled)

        menu.shown.value = null
        assertEquals("Door", frame().contentTextLine1)
    }

    /** Same name, or the same once the cluster cuts it: the place in the list is what tells them apart. */
    @Test
    fun `two actions that read alike can be told apart before firing`() {
        val long = "Garage at the house in the mountains"
        for ((first, second) in listOf("Garage" to "Garage", "$long, left" to "$long, right")) {
            actions.value = listOf(door.copy(name = first), gate.copy(name = second))
            page.onInput(FunctionId.PREVIOUS)
            assertEquals("1/2", frame().contentTextLine2)

            page.onInput(FunctionId.NEXT)
            assertEquals("2/2", frame().contentTextLine2)
        }
    }

    @Test
    fun `a single action needs no number`() {
        actions.value = listOf(door)

        assertEquals("", frame().contentTextLine2)
    }

    @Test
    fun `two actions with the same name are told apart by voice too`() = runTest(UnconfinedTestDispatcher()) {
        actions.value = listOf(door.copy(name = "Garage"), gate.copy(name = "garage "))
        val spoken = mutableListOf<List<SpeechRequest>>()
        backgroundScope.launch { page.speech.collect { spoken += it } }

        page.onInput(FunctionId.NEXT)

        assertEquals(
            listOf("Garage 1", "garage 2").map { listOf(SpeechRequest(SpeechToken.GARAGE_ACTION, SpeechArg.Text(it))) },
            spoken
        )
    }

    /** `OPEN` does not commit by itself, and here it opens a door. */
    @Test
    fun `firing is declared as a commitment and moving is not`() {
        assertEquals(
            listOf(FunctionId.SELECT),
            page.mirror().actions.filter { it.commits }.map { it.functionId }
        )
    }

    @Test
    fun `leaving is always possible`() {
        menu.put(door, GarageStatus.SENDING)

        assertEquals(NavigationAction.Pop, page.onInput(FunctionId.BACK))
        assertEquals(NavigationAction.Reset, page.onInput(FunctionId.MENU))
    }

    @Test
    fun `the cursor follows its action when the list changes under it`() {
        page.onInput(FunctionId.NEXT)

        actions.value = listOf(gate, door)
        assertEquals("Gate", frame().contentTextLine1)

        actions.value = listOf(door)
        assertEquals("Door", frame().contentTextLine1)
    }

    @Test
    fun `with every action gone the page says so and fires nothing`() {
        actions.value = emptyList()

        page.onInput(FunctionId.NEXT)
        page.onInput(FunctionId.SELECT)

        assertEquals("No Data", frame().contentTextLine1)
        assertEquals(IconId.IC_NONE, frame().rightActionIconId)
        assertTrue(fired.isEmpty())
    }

    @Test
    fun `an unnamed action still has a line`() {
        actions.value = listOf(door.copy(name = " "))

        assertEquals("Garage", frame().contentTextLine1)
    }

    @Test
    fun `it speaks the action in focus and cues the edge`() = runTest(UnconfinedTestDispatcher()) {
        val spoken = mutableListOf<List<SpeechRequest>>()
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { page.speech.collect { spoken += it } }
        backgroundScope.launch { page.cues.collect { cues += it } }

        page.onInput(FunctionId.NEXT)
        page.onInput(FunctionId.NEXT)

        assertEquals(
            listOf("Door", "Gate").map { listOf(SpeechRequest(SpeechToken.GARAGE_ACTION, SpeechArg.Text(it))) },
            spoken
        )
        assertEquals(listOf(Cue.MOVE, Cue.EDGE), cues)
    }

    @Test
    fun `the help offers to fire only while select does`() {
        val request = SpeechRequest(SpeechToken.GARAGE_ACTION, SpeechArg.Text("Door"))
        assertEquals(request, page.helpNow(request))

        menu.put(door, GarageStatus.SENDING)

        assertEquals(SpeechHelp.LEAVE, page.helpNow(request).help)
    }

    @Test
    fun `a change of state or of list redraws the page`() = runTest(UnconfinedTestDispatcher()) {
        var redraws = 0
        backgroundScope.launch { page.invalidations.collect { redraws++ } }

        menu.put(door, GarageStatus.SENDING)
        actions.value = listOf(gate)

        assertEquals(2, redraws)
    }

    /** Otherwise every step of the cursor would draw the page twice. */
    @Test
    fun `offering an action does not redraw the page`() = runTest(UnconfinedTestDispatcher()) {
        var redraws = 0
        backgroundScope.launch { page.invalidations.collect { redraws++ } }

        frame()
        page.onInput(FunctionId.NEXT)
        frame()

        assertEquals(gate, menu.shown.value?.action)
        assertEquals(0, redraws)
    }

    @Test
    fun `drawing again keeps the reference and coming back to the action does not`() {
        frame()
        val first = menu.shown.value?.reference
        frame()
        assertSame(first, menu.shown.value?.reference)

        page.onInput(FunctionId.NEXT)
        frame()
        page.onInput(FunctionId.PREVIOUS)
        frame()

        assertEquals(door, menu.shown.value?.action)
        assertNotSame(first, menu.shown.value?.reference)
    }

    @Test
    fun `leaving takes the offer back but not a request`() {
        for (way in listOf(FunctionId.BACK, FunctionId.MENU)) {
            frame()
            page.onInput(way)
            assertNull("$way", menu.shown.value)

            menu.put(door, GarageStatus.SENDING)
            page.onInput(way)
            assertEquals("$way", GarageStatus.SENDING, menu.shown.value?.status)
            menu.shown.value = null
        }
    }
}
