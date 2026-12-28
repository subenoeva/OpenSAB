package com.opensab.cluster.rootmenu

import app.cash.turbine.test
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.nav.NavigationStop
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.Cue
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Stop navigation" is on the carousel for as long as there is something it can stop. */
class RootMenuStopNavigationTest {

    private val entries = MutableStateFlow(listOf(RootMenuEntry.WEATHER, RootMenuEntry.NAVIGATION, RootMenuEntry.CALL))
    private val instruction = MutableStateFlow<NavInstruction?>(guidanceOf("maps"))
    private val available = MutableStateFlow(true)
    private var presses = 0
    private var stops = true

    private val page = RootMenuPageProvider(
        entries = entries,
        navigationStop = NavigationStop(available) { presses++; stops },
        pageFactory = { StubPageProvider(it.name, ProjectionFrame.RequestSabMode(1)) },
        copy = englishClusterText,
        musicState = null,
        navInstruction = instruction,
        activeCall = null,
        currentWeather = null,
        currentMessage = null,
        musicLoadingPageFactory = null,
        messageMenuPageFactory = null
    )

    private fun guidanceOf(app: String) =
        NavInstruction("Turn", "Street", "90 m", ManeuverType.TURN_LEFT, sourcePackage = app)

    private fun carousel() = (page.mirror().content as MirrorContent.Items).entries.map { it.lines.lastOrNull() ?: it.title }

    private fun focusOnStop() {
        repeat(2) { page.onInput(FunctionId.NEXT) }
        assertEquals(RootMenuItem.STOP_NAVIGATION, page.selectedItem)
    }

    private fun primary(): MirrorAction = page.mirror().actions.single { it.slot == MirrorSlot.PRIMARY }

    @Test
    fun `it is there only while there is something to stop, next to Navigation`() {
        assertEquals(listOf("Weather", "90 m", "Stop navigation", "Phone"), carousel())

        available.value = false
        assertEquals(listOf("Weather", "90 m", "Phone"), carousel())
    }

    @Test
    fun `a rider who hid Navigation finds it at the end`() {
        entries.value = listOf(RootMenuEntry.WEATHER, RootMenuEntry.CALL)

        assertEquals(listOf("Weather", "Phone", "Stop navigation"), carousel())
    }

    @Test
    fun `its frame says what it does under the header of navigation`() {
        focusOnStop()

        val frame = page.render(7) as ProjectionFrame.MenuScreen
        assertEquals("Navigation", frame.headerText)
        assertEquals("Stop navigation", frame.contentTextLine1)
        assertEquals("", frame.contentTextLine2)
        assertEquals(IconId.CANCEL, frame.contentIconId)
    }

    @Test
    fun `pressing it stops the guidance and leaves the rider on Navigation in the main menu`() = runTest {
        focusOnStop()

        page.cues.test {
            assertEquals(NavigationAction.Reset, page.onInput(FunctionId.SELECT))
            assertEquals(Cue.SUCCESS, awaitItem())
        }
        assertEquals(1, presses)
        assertEquals(RootMenuItem.NAVIGATION, page.selectedItem)
    }

    @Test
    fun `a stop that fails is heard and leaves everything as it was`() = runTest {
        stops = false
        focusOnStop()

        page.cues.test {
            assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))
            assertEquals(Cue.FAILURE, awaitItem())
        }
        assertEquals(RootMenuItem.STOP_NAVIGATION, page.selectedItem)
    }

    @Test
    fun `when the guidance ends by itself the cursor goes back to Navigation and not on to the next entry`() {
        focusOnStop()
        available.value = false

        assertEquals(RootMenuItem.NAVIGATION, page.selectedItem)
    }

    @Test
    fun `its coming and going does not move a cursor that is on another entry`() {
        available.value = false
        repeat(2) { page.onInput(FunctionId.NEXT) }
        assertEquals(RootMenuItem.CALL, page.selectedItem)

        available.value = true
        assertEquals(RootMenuItem.CALL, page.selectedItem)
        assertEquals(0, presses)
    }

    /** It cannot be taken back, so it needs the cluster to be showing it, and about that same app. */
    @Test
    fun `the press commits, and to the app that was guiding`() {
        assertFalse(primary().commits)
        focusOnStop()

        val stop = primary()
        assertEquals(MirrorActionToken.STOP_NAVIGATION, stop.token)
        assertTrue(stop.commits)

        instruction.value = instruction.value!!.copy(distanceFormatted = "50 m")
        assertEquals("the same guidance going on", stop.subject, primary().subject)
        instruction.value = guidanceOf("osmand")
        assertNotEquals(stop.subject, primary().subject)
    }

    @Test
    fun `the page is drawn again when it comes or goes`() = runTest {
        page.invalidations.test {
            available.value = false
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the helmet names it`() = runTest {
        page.speech.test {
            awaitItem()
            focusOnStop()
            assertEquals(SpeechToken.ROOT_STOP_NAVIGATION, expectMostRecentItem().single().token)
        }
    }
}
