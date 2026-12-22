package com.opensab.cluster.garage

import com.opensab.cluster.CuingPage
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.audio.Cue
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * The rider's webhooks as a menu: ▲/▼ choose one, ▶ fires it.
 *
 * [shown] is what this page has at the gate. A press fires the reference it holds, and never whatever
 * the list has by then: settings change on another thread.
 *
 * While that is a request and not an offer, the page shows its action and its state, the cursor is
 * held and SELECT is closed, so what is on screen is always what the last press did.
 */
class GarageMenuPageProvider(
    private val actions: StateFlow<List<GarageAction>>,
    private val shown: StateFlow<GaragePresentation?>,
    private val present: (GarageAction) -> Unit,
    private val withdraw: (GarageReference) -> Unit,
    private val submit: (GarageReference) -> Unit,
    private val copy: ClusterTextResolver
) : CuingPage, SpeakingPage {

    /** The focus follows the action; [index] is where it was, for when that action is deleted. */
    private data class Focus(val id: String?, val index: Int) {
        fun indexIn(list: List<GarageAction>): Int {
            val at = list.indexOfFirst { it.id == id }
            return if (at >= 0) at else index.coerceIn(0, list.lastIndex.coerceAtLeast(0))
        }
    }

    override val name: String = "GarageMenu"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    private val _cues = cueEmitter()
    override val cues: Flow<Cue> = _cues.asSharedFlow()

    private val focus = MutableStateFlow(Focus(id = null, index = 0))

    private val run: GaragePresentation? get() = shown.value?.takeIf { it.status != GarageStatus.READY }

    private val offer: GaragePresentation? get() = shown.value?.takeIf { it.status == GarageStatus.READY }

    /** Drawing the same action again keeps its reference; anything else about it makes a new one. */
    private fun offer(action: GarageAction?) {
        if (action == offer?.action) return
        if (action == null) takeBack() else present(action)
    }

    private fun takeBack() {
        offer?.let { withdraw(it.reference) }
    }

    override val speech: Flow<List<SpeechRequest>> =
        combine(focus, actions) { focus, list -> list.getOrNull(focus.indexIn(list))?.let { spokenLabelOf(it, list) } }
            .filterNotNull()
            .distinctUntilChanged()
            .map { listOf(SpeechRequest(SpeechToken.GARAGE_ACTION, SpeechArg.Text(it))) }

    /** While a run is up SELECT does nothing, and the voice must not offer it. */
    override fun helpNow(request: SpeechRequest): SpeechRequest =
        if (run == null) request else request.copy(help = SpeechHelp.LEAVE)

    /** An offer changes because the page was drawn: only a request, or its end, has to draw it. */
    override val invalidations: Flow<Unit> = merge(
        redrawOn(actions),
        shown.map { state -> state?.takeIf { it.status != GarageStatus.READY } }.distinctUntilChanged().drop(1).map { }
    )

    private fun labelOf(action: GarageAction): String =
        action.name.ifBlank { copy.resolve(ClusterToken.HEADER_GARAGE) }

    /** Two actions with one name would sound the same, and moving between them would say nothing. */
    private fun spokenLabelOf(action: GarageAction, list: List<GarageAction>): String {
        val label = labelOf(action).trim()
        val shared = list.count { labelOf(it).trim().equals(label, ignoreCase = true) } > 1
        return if (shared) "$label ${list.indexOf(action) + 1}" else label
    }

    override fun render(requestId: Int): ProjectionFrame {
        val list = actions.value
        val index = focus.value.indexIn(list)
        val running = run
        val idle = list.getOrNull(index).takeIf { running == null }
        val drawn = running?.action ?: list.getOrNull(index)
        // A frame read for the mirror or for a comparison never reaches the cluster: it offers nothing.
        if (requestId != MIRROR_REQUEST_ID) offer(idle)

        val upIcon = if (running == null && index > 0) IconId.MENU_ARROW_UP else IconId.IC_NONE
        val downIcon =
            if (running == null && index < list.lastIndex) IconId.MENU_ARROW_DOWN else IconId.IC_NONE
        val rightIcon = if (idle != null) IconId.MENU_ARROW_RIGHT else IconId.IC_NONE

        // Idle, the line holds the place in the list: the cluster cuts long names and nothing stops two
        // from being equal, and the rider has to know which door this is before opening it.
        val state = when (running?.status) {
            GarageStatus.SENDING -> copy.resolve(ClusterToken.GARAGE_SENDING)
            GarageStatus.DONE -> copy.resolve(ClusterToken.GARAGE_DONE)
            GarageStatus.INVALID, GarageStatus.NOT_SENT, GarageStatus.REFUSED -> copy.resolve(ClusterToken.GARAGE_FAILED)
            GarageStatus.UNCERTAIN -> copy.resolve(ClusterToken.GARAGE_UNCERTAIN)
            GarageStatus.READY, null -> if (list.size > 1) "${index + 1}/${list.size}" else ""
        }

        return ProjectionFrame.MenuScreen(
            requestId = requestId,
            headerBgColorId = ColorId.BLUE,
            headerText = copy.resolve(ClusterToken.HEADER_GARAGE),
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.BLUE_LIGHT,
            upActionIconId = upIcon,
            upActionIconTintColorId = ARROW_TINT.takeIf { upIcon != IconId.IC_NONE },
            downActionIconId = downIcon,
            downActionIconTintColorId = ARROW_TINT.takeIf { downIcon != IconId.IC_NONE },
            leftActionIconId = IconId.MENU_ARROW_LEFT,
            leftActionIconTintColorId = ARROW_TINT,
            rightActionIconId = rightIcon,
            rightActionIconTintColorId = ARROW_TINT.takeIf { rightIcon != IconId.IC_NONE },
            // Never an icon: the cluster rejects one next to a second line, and that line is the state.
            contentIconId = IconId.IC_NONE,
            contentIconTintColorId = null,
            contentTextLine1 = drawn?.let(::labelOf) ?: copy.resolve(ClusterToken.EMPTY_DATA),
            contentTextColorIdLine1 = ColorId.PURE_WHITE,
            contentTextLine2 = state,
            contentTextColorIdLine2 = ColorId.PURE_WHITE.takeIf { state.isNotEmpty() }
        )
    }

    override fun mirror(): MirrorPage = mirrorPageOf(
        name,
        render(MIRROR_REQUEST_ID),
        actions = listOf(
            MirrorAction(
                token = MirrorActionToken.CAROUSEL_PREVIOUS,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.UP,
                aliases = setOf(FunctionId.VOLUME_UP)
            ),
            MirrorAction(
                token = MirrorActionToken.CAROUSEL_NEXT,
                functionId = FunctionId.NEXT,
                slot = MirrorSlot.DOWN,
                aliases = setOf(FunctionId.VOLUME_DOWN)
            ),
            // Opens a door, which `OPEN` alone does not tell the engine. No plain touch may do it.
            MirrorAction(
                token = MirrorActionToken.OPEN,
                functionId = FunctionId.SELECT,
                slot = MirrorSlot.PRIMARY,
                enabled = run == null && actions.value.isNotEmpty(),
                commitsHere = true,
                subject = offer?.reference,
                purpose = MirrorPurpose.TriggerGarage(offer?.reference)
            ),
            MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT),
            MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        )
    )

    override fun onInput(functionId: FunctionId): NavigationAction = when (functionId) {
        FunctionId.PREVIOUS, FunctionId.VOLUME_UP -> {
            moveCursor(-1)
            NavigationAction.Invalidate
        }

        FunctionId.NEXT, FunctionId.VOLUME_DOWN -> {
            moveCursor(+1)
            NavigationAction.Invalidate
        }

        FunctionId.SELECT -> fireOffer()

        FunctionId.BACK -> NavigationAction.Pop.also { takeBack() }

        FunctionId.MENU -> NavigationAction.Reset.also { takeBack() }

        else -> NavigationAction.None
    }

    private fun fireOffer(): NavigationAction {
        val offered = offer ?: return NavigationAction.None
        // Edited or deleted since it was drawn: the rider has to see what there is now.
        if (offered.action !in actions.value) return NavigationAction.Invalidate
        // The state it sets redraws the page through [invalidations].
        submit(offered.reference)
        return NavigationAction.None
    }

    private fun moveCursor(step: Int) {
        val list = actions.value
        val before = focus.value.indexIn(list)
        val after = if (run != null) before else (before + step).coerceIn(0, list.lastIndex.coerceAtLeast(0))
        // Written at the edge too, which anchors a focus still on "the first one" to the action itself.
        list.getOrNull(after)?.let { focus.value = Focus(it.id, after) }
        _cues.tryEmit(if (after == before) Cue.EDGE else Cue.MOVE)
    }

    private companion object {
        val ARROW_TINT = ColorId.PURE_BLACK
    }
}
