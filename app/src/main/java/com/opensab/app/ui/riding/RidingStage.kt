package com.opensab.app.ui.riding

import com.opensab.app.ui.dashboard.mirror.target
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState

/** What the menu is showing: the page the engine has mounted, or why there is none. */
sealed interface RidingStage {

    data object Disconnected : RidingStage

    /** The link is coming up, or it is up and the engine has not said anything yet. */
    data object Connecting : RidingStage

    /**
     * The dash shows its own screen. [overdue] once it was asked for the screen and kept it, [refused] if it
     * turned the request down, [unanswered] if nobody answered it.
     */
    data class DashKeepsScreen(val overdue: Boolean, val refused: Boolean = false, val unanswered: Boolean = false) : RidingStage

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
            else RidingStage.DashKeepsScreen(overdue = mirror.grantOverdue, refused = mirror.refused, unanswered = mirror.unanswered)
        is MirrorState.Projecting -> RidingStage.Live(mirror)
    }
}

/** What the system back gesture does. */
internal sealed interface RidingBack {
    data class Press(val functionId: FunctionId, val renderToken: Long) : RidingBack

    /** Nothing of its own to leave: the gesture is the app's. */
    data object Leave : RidingBack

    /** Taken and ignored: leaving by accident would hide what the rider has to answer. */
    data object Stay : RidingBack
}

/** The actions that leave what is on screen, whichever button carries them. */
private val leavingTokens = setOf(
    MirrorActionToken.GO_BACK,
    MirrorActionToken.DISMISS,
    MirrorActionToken.DISMISS_MESSAGE,
    MirrorActionToken.CANCEL_DICTATION
)

/**
 * What the gesture does with this on screen. Nothing at all while there is an alert, whatever the
 * link and the cluster are doing.
 *
 * Chosen by what the action means and not by the BACK button: BACK pauses the music, turns down a call
 * and cancels a crash alert, and the gesture must do none of them. On an alert or a call that rings it
 * does nothing at all, and one that is up it leaves going on. A page with no way out of its own goes to
 * the menu, and at the root of the carousel the gesture is the app's.
 */
internal fun RidingStage.back(alertUp: Boolean = false): RidingBack {
    if (alertUp) return RidingBack.Stay
    val mirror = (this as? RidingStage.Live)?.mirror ?: return RidingBack.Leave
    if (mirror.page.alertRun != null) return RidingBack.Stay
    if (mirror.popUp == null && mirror.page.content.isRingingCall) return RidingBack.Stay
    val leave = (mirror.popUp?.actions ?: mirror.page.actions)
        .firstOrNull { it.enabled && it.purpose == MirrorPurpose.Ordinary && it.token in leavingTokens }
        ?: mirror.menuAction()
        ?: return RidingBack.Leave
    return RidingBack.Press(leave.functionId, mirror.renderToken)
}

/** The offer the page on screen can open with, or null when it is not about a door or cannot now. */
internal val RidingStage.garagePurpose: MirrorPurpose.TriggerGarage?
    get() = (this as? RidingStage.Live)?.mirror?.takeIf { it.popUp == null && it.page.alertRun == null }
        ?.page?.actions?.firstNotNullOfOrNull { it.purpose as? MirrorPurpose.TriggerGarage }

internal val MirrorContent.isLiveCall: Boolean
    get() = this is MirrorContent.Call && (status == CallStatus.RINGING || status == CallStatus.ACTIVE)

internal val MirrorContent.isRingingCall: Boolean
    get() = this is MirrorContent.Call && status == CallStatus.RINGING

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
    if (popUp != null || index !in items.entries.indices) return null
    if (index != items.selectedIndex) return RidingTap.Select(index)
    return page.actions
        .firstOrNull { it.token == MirrorActionToken.OPEN && it.enabled && it.purpose == MirrorPurpose.Ordinary }
        ?.let { RidingTap.Press(it.functionId) }
}

/**
 * What a finger is aiming at when it lands on [action]. A touch that began on one target must not
 * act on another, so the screen gives up the gesture when this changes under it. What the page says is
 * not part of it: the object is told by [MirrorAction.subject].
 */
internal fun MirrorState.Projecting.targetOf(action: MirrorAction): Any = listOf(mount, popUp?.id, action.target)

/** The way back to the carousel, when there is somewhere to come back from. */
internal fun MirrorState.Projecting.menuAction(): MirrorAction? =
    page.actions.firstOrNull { it.slot == MirrorSlot.HEADER && it.enabled }
        ?.takeIf { popUp == null && trail.size > 1 }

/** The menu button of the header. A call that rings has two answers and no way around them. */
internal fun MirrorState.Projecting.menuButton(): MirrorAction? = menuAction()?.takeUnless { page.content.isRingingCall }

/** The page's actions laid out for a gloved thumb: one main button, its neighbours, and the volume. */
internal data class RidingPad(
    val primary: MirrorAction?,
    val side: List<MirrorAction>,
    val volume: List<MirrorAction>
)

private val volumeOrder =
    listOf(MirrorActionToken.VOLUME_DOWN, MirrorActionToken.VOLUME_MUTE, MirrorActionToken.VOLUME_UP)

private val cursorTokens = setOf(MirrorActionToken.CAROUSEL_PREVIOUS, MirrorActionToken.CAROUSEL_NEXT)

private val callTokens =
    setOf(MirrorActionToken.ACCEPT_CALL, MirrorActionToken.REJECT_CALL, MirrorActionToken.HANG_UP)

/** What a list offers by touching its entries. */
private val listTokens = cursorTokens + MirrorActionToken.OPEN

/**
 * What a list does by touching it gets no button of its own, and neither does anything a plain touch
 * must not do. The telephone buttons are there while there is a call for them, and a volume key that
 * does nothing is not drawn. While it rings there are two answers and nothing to miss them for.
 *
 * Without [focusInSight] the rider has turned the list and cannot see the entry under the cursor, so
 * nothing that acts on it answers: a reply is never sent unless it is on the screen. The way out does.
 */
internal fun ridingPadOf(page: MirrorPage, focusInSight: Boolean = true): RidingPad {
    val blind = page.content is MirrorContent.Items && !focusInSight
    val ringing = page.content.isRingingCall
    val actions = page.actions.filter { action ->
        action.purpose == MirrorPurpose.Ordinary && when (action.token) {
            in callTokens -> action.enabled && page.content.isLiveCall
            in volumeOrder -> action.enabled && !ringing
            in listTokens -> page.content !is MirrorContent.Items
            else -> true
        }
    }.map { if (blind && (it.slot == MirrorSlot.PRIMARY || it.commits)) it.copy(enabled = false) else it }
    val primary = actions.firstOrNull { it.slot == MirrorSlot.PRIMARY }
    val rest = actions.filter { it !== primary && it.slot != MirrorSlot.HEADER }
    val (volume, side) = rest.partition { it.token in volumeOrder }
    return RidingPad(primary, side, volume.sortedBy { volumeOrder.indexOf(it.token) })
}
