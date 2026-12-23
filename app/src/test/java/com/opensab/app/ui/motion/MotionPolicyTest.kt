package com.opensab.app.ui.motion

import com.opensab.app.ui.motion.MotionPlace.Screen
import com.opensab.app.ui.navigation.TopLevelTab
import com.opensab.app.ui.navigation.TopLevelTab.MOTO
import com.opensab.app.ui.navigation.TopLevelTab.RIDES
import com.opensab.app.ui.navigation.TopLevelTab.SETTINGS
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Test

class MotionPolicyTest {

    private fun screens(from: MotionPlace, to: MotionPlace, rtl: Boolean = false, reduced: Boolean = false) =
        MotionPolicy.screens(from, to, rtl, reduced)

    private fun tabs(from: TopLevelTab?, to: TopLevelTab?, rtl: Boolean = false) = screens(MotionPlace(from), MotionPlace(to), rtl)

    @Test
    fun aTabComesFromTheSideItIsOnInTheBar() {
        assertEquals(ScreenMotion.Tab(1), tabs(MOTO, RIDES))
        assertEquals(ScreenMotion.Tab(1), tabs(MOTO, SETTINGS))
        assertEquals(ScreenMotion.Tab(-1), tabs(SETTINGS, RIDES))
        assertEquals(ScreenMotion.Tab(-1), tabs(MOTO, RIDES, rtl = true))
        assertEquals(ScreenMotion.Tab(1), tabs(SETTINGS, RIDES, rtl = true))
    }

    @Test
    fun whatIsNotClearlyAChangeOfTabMovesAsWithinOne() {
        assertEquals(ScreenMotion.Within, tabs(RIDES, RIDES))
        assertEquals(ScreenMotion.Within, tabs(null, RIDES))
        assertEquals(ScreenMotion.Within, tabs(RIDES, null))
    }

    @Test
    fun ridingModeFadesInAndOut() {
        val riding = MotionPlace(MOTO, Screen.RIDING)
        assertEquals(ScreenMotion.Fade, screens(MotionPlace(MOTO, Screen.DASHBOARD), riding))
        assertEquals(ScreenMotion.Fade, screens(riding.copy(tab = null), MotionPlace(MOTO, Screen.DASHBOARD)))
        assertEquals(ScreenMotion.Fade, screens(riding.copy(tab = null), MotionPlace(MOTO, Screen.SCAN)))
    }

    @Test
    fun losingTheMotorcycleIsShownAtOnce() {
        assertEquals(ScreenMotion.None, screens(MotionPlace(null, Screen.DASHBOARD), MotionPlace(MOTO, Screen.SCAN)))
        assertEquals(ScreenMotion.Within, screens(MotionPlace(null, Screen.SCAN), MotionPlace(MOTO, Screen.DASHBOARD)))
    }

    @Test
    fun nothingMovesWhenTheRiderAskedForLess() {
        val all = Screen.entries.flatMap { screen -> (TopLevelTab.entries + null).map { MotionPlace(it, screen) } }
        for (from in all) for (to in all) assertEquals("$from to $to", ScreenMotion.None, screens(from, to, reduced = true))
        assertEquals(0, page(menu, music, reduced = true))
    }

    // region The pages of riding mode

    private fun projecting(content: MirrorContent, vararg trail: String) =
        MirrorState.Projecting(MirrorPage(trail.last(), null, emptyList(), ColorId.BLUE, emptyList(), content), trail = trail.toList(), mount = Any())

    private val menu = projecting(MirrorContent.Items(emptyList(), 0), "Root")
    private val music = projecting(MirrorContent.Music("Song", "Band", null, playing = true), "Root", "Music")
    private val lines = projecting(MirrorContent.Lines, "Root", "Music", "About")
    private val call = projecting(MirrorContent.Call("Alice", "1", CallStatus.RINGING), "Root", "Call")

    private fun page(from: MirrorState.Projecting, to: MirrorState.Projecting, rtl: Boolean = false, reduced: Boolean = false) =
        MotionPolicy.ridingPage(from, to, rtl, reduced)

    @Test
    fun aPageComesFromTheSideOfItsLevel() {
        assertEquals(1, page(menu, music))
        assertEquals(1, page(music, lines))
        assertEquals(-1, page(lines, music))
        assertEquals(-1, page(menu, music, rtl = true))
        assertEquals(1, page(lines, music, rtl = true))
    }

    @Test
    fun aPageWithRowsToTouchIsThereAtOnce() {
        assertEquals(0, page(music, menu))
        assertEquals(0, page(menu, projecting(MirrorContent.Items(emptyList(), 0), "Root", "Calls")))
    }

    @Test
    fun whatInterruptsIsThereAtOnceAndSoIsWhatItLeaves() {
        val interruptions = listOf(
            call,
            projecting(MirrorContent.Message("Bob", "Chat", "Hi"), "Root", "Message"),
            projecting(MirrorContent.Volume(10, muted = false), "Root", "Volume"),
            projecting(MirrorContent.Listening, "Root", "Voice"),
            projecting(MirrorContent.Busy, "Root", "Busy"),
            music.copy(popUp = MirrorPopUp("id", "Hi", PopUpPriority.INCOMING_CALL, emptyList())),
        )
        for (other in interruptions) {
            assertEquals("to ${other.page.content}", 0, page(menu, other))
            assertEquals("from ${other.page.content}", 0, page(other, lines))
        }
    }

    @Test
    fun aChangeNobodyCanTellTheWayOfIsThereAtOnce() {
        assertEquals("the same page again", 0, page(music, music.copy(renderToken = 9)))
        assertEquals("a page beside it", 0, page(music, projecting(MirrorContent.Lines, "Root", "Weather")))
        assertEquals("another branch", 0, page(music, projecting(MirrorContent.Lines, "Root", "Weather", "Hours")))
    }

    // endregion
}
