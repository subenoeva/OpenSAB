package com.opensab.app.ui.riding

import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState

/** What riding mode is showing: the page the engine has mounted, or why there is none. */
sealed interface RidingStage {

    data object Disconnected : RidingStage

    /** The link is coming up, or it is up and the engine has not said anything yet. */
    data object Connecting : RidingStage

    /** The dash shows its own screen. [overdue] once it was asked for the screen and kept it. */
    data class DashKeepsScreen(val overdue: Boolean) : RidingStage

    data object WaitingForDash : RidingStage

    data class Live(val mirror: MirrorState.Projecting) : RidingStage
}

/**
 * The session goes first: a page left over from a link that dropped must not be offered as if its
 * buttons still reached the motorcycle.
 */
internal fun ridingStageOf(session: SabSessionState, mirror: MirrorState): RidingStage = when (session) {
    SabSessionState.Disconnected, is SabSessionState.Error -> RidingStage.Disconnected
    is SabSessionState.Connecting -> RidingStage.Connecting
    is SabSessionState.Connected -> when (mirror) {
        MirrorState.Idle -> RidingStage.Connecting
        is MirrorState.ClusterOwnsScreen ->
            if (mirror.handoverPending) RidingStage.WaitingForDash
            else RidingStage.DashKeepsScreen(overdue = mirror.grantOverdue)
        is MirrorState.Projecting -> RidingStage.Live(mirror)
    }
}

/** What the system back gesture does. */
internal sealed interface RidingBack {
    data class Press(val functionId: FunctionId, val renderToken: Long) : RidingBack
    data object Close : RidingBack
}

/** The actions that leave what is on screen, whichever button carries them. */
private val leavingTokens = setOf(
    MirrorActionToken.GO_BACK,
    MirrorActionToken.DISMISS,
    MirrorActionToken.DISMISS_MESSAGE,
    MirrorActionToken.CANCEL_DICTATION
)

/**
 * Chosen by what the action means and not by the BACK button: BACK pauses the music and hangs up a
 * call, and the gesture must do neither. A page with no way out of its own goes to the menu, and
 * the root of the carousel closes the screen.
 */
internal fun RidingStage.back(): RidingBack {
    val mirror = (this as? RidingStage.Live)?.mirror ?: return RidingBack.Close
    val leave = (mirror.popUp?.actions ?: mirror.page.actions)
        .firstOrNull { it.enabled && it.token in leavingTokens }
        ?: mirror.menuAction()
        ?: return RidingBack.Close
    return RidingBack.Press(leave.functionId, mirror.renderToken)
}

/** What touching an entry of the list does. */
internal sealed interface RidingTap {
    data class Select(val index: Int) : RidingTap
    data class Press(val functionId: FunctionId) : RidingTap
}

/**
 * Another entry is selected; the active one is opened. Only `OPEN` answers that second touch: an
 * entry that calls or sends waits for the button that says so.
 */
internal fun MirrorState.Projecting.tapOn(index: Int): RidingTap? {
    val items = page.content as? MirrorContent.Items ?: return null
    if (popUp != null) return null
    if (index != items.selectedIndex) return RidingTap.Select(index)
    return page.actions
        .firstOrNull { it.token == MirrorActionToken.OPEN && it.enabled }
        ?.let { RidingTap.Press(it.functionId) }
}

/** The way back to the carousel, when there is somewhere to come back from. */
internal fun MirrorState.Projecting.menuAction(): MirrorAction? =
    page.actions.firstOrNull { it.slot == MirrorSlot.HEADER && it.enabled }
        ?.takeIf { popUp == null && trail.size > 1 }

/** The page's actions laid out for a gloved thumb: one main button, its neighbours, and the volume. */
internal data class RidingPad(
    val primary: MirrorAction?,
    val side: List<MirrorAction>,
    val volume: List<MirrorAction>
)

private val volumeOrder =
    listOf(MirrorActionToken.VOLUME_DOWN, MirrorActionToken.VOLUME_MUTE, MirrorActionToken.VOLUME_UP)

private val cursorTokens = setOf(MirrorActionToken.CAROUSEL_PREVIOUS, MirrorActionToken.CAROUSEL_NEXT)

/** Previous and next are left out over a list, where touching an entry reaches it directly. */
internal fun ridingPadOf(page: MirrorPage): RidingPad {
    val primary = page.actions.firstOrNull { it.slot == MirrorSlot.PRIMARY }
    val rest = page.actions.filter { action ->
        action !== primary && action.slot != MirrorSlot.HEADER &&
            !(page.content is MirrorContent.Items && action.token in cursorTokens)
    }
    val (volume, side) = rest.partition { it.token in volumeOrder }
    return RidingPad(primary, side, volume.sortedBy { volumeOrder.indexOf(it.token) })
}
