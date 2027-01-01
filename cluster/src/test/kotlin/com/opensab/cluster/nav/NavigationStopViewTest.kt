package com.opensab.cluster.nav

import app.cash.turbine.test
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.RecordingNavigationManager
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Stop navigation" is behind the turn, one press up or down, for as long as there is something it can stop. */
class NavigationStopViewTest {

    private val navigation = RecordingNavigationManager().apply {
        state.value = guidanceOf("maps")
        canStopGuidance.value = true
    }
    private val volume = RecordingVolumeSource()
    private val stop = NavigationStop(navigation.canStopGuidance, navigation::stopGuidance)
    private val page =
        NavigationPageProvider(navigation.currentInstruction, englishClusterText, navigation, volume, stop, routeWriter = englishRouteWriter)

    private fun guidanceOf(app: String) =
        NavInstruction("Turn", "Street", "90 m", ManeuverType.TURN_LEFT, sourcePackage = app)

    private fun isOnStop() = page.mirror().lines == listOf("Stop navigation")

    private fun openStop() {
        page.onInput(FunctionId.NEXT)
        assertTrue(isOnStop())
    }

    private fun primary(): MirrorAction = page.mirror().actions.single { it.slot == MirrorSlot.PRIMARY }

    private fun actions() = page.mirror().actions.associate { it.functionId to it.token }

    @Test
    fun `it opens on the turn`() {
        assertEquals("90 m - Street", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine1)
        assertEquals(MirrorActionToken.REPEAT_MANEUVER, primary().token)
    }

    @Test
    fun `up and down go to stop navigation and back to the turn`() {
        for (key in listOf(FunctionId.PREVIOUS, FunctionId.NEXT, FunctionId.VOLUME_UP, FunctionId.VOLUME_DOWN)) {
            assertEquals(NavigationAction.Invalidate, page.onInput(key))
            assertTrue("$key", isOnStop())
            assertEquals(NavigationAction.Invalidate, page.onInput(key))
            assertFalse("$key", isOnStop())
        }
    }

    @Test
    fun `changing view sounds like moving a cursor`() = runTest {
        page.cues.test {
            page.onInput(FunctionId.NEXT)
            assertEquals(Cue.MOVE, awaitItem())
        }
    }

    @Test
    fun `no key touches the volume while guiding`() {
        repeat(2) {
            for (key in FunctionId.entries.filter { it.name.startsWith("VOLUME") }) page.onInput(key)
            page.onInput(FunctionId.PREVIOUS)
        }

        assertEquals(0, volume.totalCalls)
    }

    @Test
    fun `its frame is the one it had on the carousel, plus the way back`() {
        openStop()

        val frame = page.render(7) as ProjectionFrame.MenuScreen
        assertEquals(7, frame.requestId)
        assertEquals("Navigation", frame.headerText)
        assertEquals("Stop navigation", frame.contentTextLine1)
        assertEquals("", frame.contentTextLine2)
        assertEquals(IconId.CANCEL, frame.contentIconId)
        assertEquals(ColorId.GREEN, frame.headerBgColorId)
        assertEquals(ColorId.GREEN_LIGHT, frame.bodyBgColorId)
        assertEquals(
            listOf(IconId.MENU_ARROW_UP, IconId.MENU_ARROW_DOWN, IconId.MENU_ARROW_LEFT, IconId.MENU_ARROW_RIGHT),
            listOf(frame.upActionIconId, frame.downActionIconId, frame.leftActionIconId, frame.rightActionIconId)
        )
    }

    @Test
    fun `the phone offers the same keys on both views`() {
        val shared = mapOf(
            FunctionId.BACK to MirrorActionToken.GO_BACK,
            FunctionId.PREVIOUS to MirrorActionToken.CAROUSEL_PREVIOUS,
            FunctionId.NEXT to MirrorActionToken.CAROUSEL_NEXT,
            FunctionId.MENU to MirrorActionToken.OPEN_ROOT_MENU
        )
        assertEquals(shared + (FunctionId.SELECT to MirrorActionToken.REPEAT_MANEUVER), actions())

        openStop()
        assertEquals(shared + (FunctionId.SELECT to MirrorActionToken.STOP_NAVIGATION), actions())
        assertEquals("the phone does not draw the turn over it", MirrorContent.Lines, page.mirror().content)
    }

    @Test
    fun `select repeats the turn on the turn and stops nothing`() {
        assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))

        assertEquals(1, navigation.repeatManeuverCalls)
        assertEquals(0, navigation.stopGuidanceCalls)
    }

    @Test
    fun `select on stop navigation stops the guidance and goes to the main menu`() {
        openStop()

        assertEquals(NavigationAction.Reset, page.onInput(FunctionId.SELECT))
        assertEquals(1, navigation.stopGuidanceCalls)
        assertEquals(0, navigation.repeatManeuverCalls)
    }

    @Test
    fun `a stop that fails is heard and leaves everything as it was`() = runTest {
        navigation.stops = false
        openStop()

        page.cues.test {
            assertEquals(NavigationAction.None, page.onInput(FunctionId.SELECT))
            assertEquals(Cue.FAILURE, awaitItem())
        }
        assertTrue(isOnStop())
    }

    @Test
    fun `back and menu leave from stop navigation too`() {
        openStop()

        assertEquals(NavigationAction.Pop, page.onInput(FunctionId.BACK))
        assertEquals(NavigationAction.Reset, page.onInput(FunctionId.MENU))
        assertEquals(0, navigation.stopGuidanceCalls)
    }

    @Test
    fun `guidance that nothing can stop has no other view, and still no volume`() {
        navigation.canStopGuidance.value = false

        for (key in listOf(FunctionId.PREVIOUS, FunctionId.NEXT)) {
            assertEquals(NavigationAction.None, page.onInput(key))
            assertFalse(isOnStop())
        }
        assertEquals(setOf(FunctionId.SELECT, FunctionId.BACK, FunctionId.MENU), actions().keys)
        assertEquals(0, volume.totalCalls)
    }

    @Test
    fun `without guidance there is no other view`() {
        navigation.state.value = null

        assertEquals(NavigationAction.None, page.onInput(FunctionId.NEXT))
        assertEquals(listOf("No Navigation"), page.mirror().lines)
    }

    @Test
    fun `guidance that ends on stop navigation leaves the next one on its turn`() = runTest {
        openStop()

        page.invalidations.test {
            navigation.state.value = null
            awaitItem()
            assertEquals(listOf("No Navigation"), page.mirror().lines)
            navigation.state.value = guidanceOf("maps")
            awaitItem()
            assertFalse(isOnStop())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** A frame on its way to the cluster drops the press that commits, and the distance changes every second. */
    @Test
    fun `the turn going on underneath does not draw stop navigation again`() = runTest {
        page.invalidations.test {
            navigation.state.value = navigation.state.value!!.copy(distanceFormatted = "80 m")
            awaitItem()
            openStop()
            navigation.state.value = navigation.state.value!!.copy(distanceFormatted = "70 m")
            expectNoEvents()
            navigation.canStopGuidance.value = false
            awaitItem()
            assertFalse(isOnStop())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** It cannot be taken back, so it needs the cluster to be showing it, and about that same app. */
    @Test
    fun `the press commits, and to the app that was guiding`() {
        assertFalse(primary().commits)
        openStop()

        val drawn = primary()
        assertTrue(drawn.commits)
        navigation.state.value = navigation.state.value!!.copy(distanceFormatted = "50 m")
        assertEquals("the same guidance going on", drawn.subject, primary().subject)
        navigation.state.value = guidanceOf("osmand")
        assertNotEquals(drawn.subject, primary().subject)
    }

    @Test
    fun `the helmet names each view as it opens`() = runTest {
        page.speech.test {
            assertEquals(listOf(SpeechRequest.helpOnly(SpeechHelp.NAVIGATION)), awaitItem())
            openStop()
            assertEquals(listOf(SpeechRequest(SpeechToken.NAV_STOP)), awaitItem())
            page.onInput(FunctionId.NEXT)
            assertEquals(listOf(SpeechRequest.helpOnly(SpeechHelp.NAVIGATION)), awaitItem())
        }
    }

    @Test
    fun `coming back to stop navigation after a call names it again`() = runTest {
        openStop()

        repeat(2) { assertEquals(listOf(SpeechRequest(SpeechToken.NAV_STOP)), page.speech.first()) }
    }

    @Test
    fun `the help never offers what is not there any more`() = runTest {
        val onTurn = page.speech.first().single()
        navigation.canStopGuidance.value = false
        assertEquals(SpeechHelp.NAVIGATION_WITHOUT_STOP, page.helpNow(onTurn).help)
        assertEquals(SpeechHelp.NAVIGATION_WITHOUT_STOP, page.helpNow(SpeechRequest(SpeechToken.NAV_STOP)).help)

        navigation.state.value = null
        assertEquals(SpeechHelp.LEAVE, page.helpNow(onTurn).help)
        assertEquals(SpeechHelp.LEAVE, page.helpNow(SpeechRequest(SpeechToken.NAV_STOP)).help)
    }

    // --- The main menu ---------------------------------------------------------------------------

    private val menu = RootMenuPageProvider(
        entries = MutableStateFlow(listOf(RootMenuEntry.WEATHER, RootMenuEntry.NAVIGATION, RootMenuEntry.CALL)),
        navigationStop = stop,
        pageFactory = { StubPageProvider(it.name, ProjectionFrame.RequestSabMode(1)) },
        copy = englishClusterText,
        musicState = null,
        navInstruction = navigation.currentInstruction,
        activeCall = null,
        currentWeather = null,
        currentMessage = null,
        musicLoadingPageFactory = null,
        messageMenuPageFactory = null,
        routeWriter = englishRouteWriter
    )

    @Test
    fun `the main menu only has Navigation while guiding`() {
        val entries = (menu.mirror().content as MirrorContent.Items).entries

        assertEquals(listOf("Weather", "90 m", "Phone"), entries.map { it.lines.lastOrNull() ?: it.title })
    }

    /** The page that stops is gone before anything of its own could sound. */
    @Test
    fun `the main menu sounds the stop once`() = runTest {
        openStop()
        page.onInput(FunctionId.SELECT)

        menu.cues.test {
            assertEquals(Cue.SUCCESS, awaitItem())
        }
        menu.cues.test { expectNoEvents() }
    }

    @Test
    fun `a stop that failed is not sounded again by the main menu`() = runTest {
        navigation.stops = false
        openStop()
        page.onInput(FunctionId.SELECT)

        menu.cues.test { expectNoEvents() }
    }
}
