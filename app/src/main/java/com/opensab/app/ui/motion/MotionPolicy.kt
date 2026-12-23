package com.opensab.app.ui.motion

import com.opensab.app.ui.navigation.TopLevelTab
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorState
import kotlin.math.sign

/** How one screen gives way to another. */
internal sealed interface ScreenMotion {
    data object None : ScreenMotion

    /** Within a tab, the push or the pop the app always had. */
    data object Within : ScreenMotion

    /** Into riding mode or out of it. */
    data object Fade : ScreenMotion

    /** [sign] is the side the new tab comes from: 1 the right, -1 the left. */
    data class Tab(val sign: Int) : ScreenMotion
}

/** A screen of the display. [tab] is null when it is no longer in any, or in more than one. */
internal data class MotionPlace(val tab: TopLevelTab?, val screen: Screen = Screen.OTHER) {
    enum class Screen { SCAN, DASHBOARD, RIDING, OTHER }
}

/** What moves and which way, as pure functions. Whatever is urgent or not understood does not move. */
internal object MotionPolicy {

    /** From [from] to [to]. The screen of a link that is gone does not linger. */
    fun screens(from: MotionPlace, to: MotionPlace, rtl: Boolean, reduced: Boolean): ScreenMotion = when {
        reduced -> ScreenMotion.None
        from.screen == MotionPlace.Screen.DASHBOARD && to.screen == MotionPlace.Screen.SCAN -> ScreenMotion.None
        from.screen == MotionPlace.Screen.RIDING || to.screen == MotionPlace.Screen.RIDING -> ScreenMotion.Fade
        from.tab == null || to.tab == null || from.tab == to.tab -> ScreenMotion.Within
        else -> ScreenMotion.Tab((to.tab.ordinal - from.tab.ordinal).sign.mirrored(rtl))
    }

    /**
     * The side a page of riding mode comes from, 1 the right and -1 the left, or 0 to have it there at
     * once. Only a page with nothing to touch moves, and only a level down or up the menu: what
     * interrupts and what it leaves behind never do.
     */
    fun ridingPage(from: MirrorState.Projecting, to: MirrorState.Projecting, rtl: Boolean, reduced: Boolean): Int {
        if (reduced || !(from.isStill || from.isMenu) || !to.isStill) return 0
        val deeper = to.trail.size - from.trail.size
        val shared = minOf(from.trail.size, to.trail.size)
        if (deeper == 0 || from.trail.take(shared) != to.trail.take(shared)) return 0
        return deeper.sign.mirrored(rtl)
    }

    /** Whether [page] may stay a moment while another one takes its place: never with something to touch. */
    fun mayLinger(page: MirrorState.Projecting): Boolean = page.isStill

    private val MirrorState.Projecting.isOrdinary get() = popUp == null && page.alertRun == null

    private val MirrorState.Projecting.isMenu get() = isOrdinary && page.content is MirrorContent.Items

    private val MirrorState.Projecting.isStill
        get() = isOrdinary && when (page.content) {
            is MirrorContent.Music, is MirrorContent.Navigation, is MirrorContent.Weather, MirrorContent.Lines -> true
            is MirrorContent.Items, is MirrorContent.Volume, is MirrorContent.Call, is MirrorContent.Message,
            MirrorContent.Listening, MirrorContent.Busy -> false
        }

    private fun Int.mirrored(rtl: Boolean) = if (rtl) -this else this
}
