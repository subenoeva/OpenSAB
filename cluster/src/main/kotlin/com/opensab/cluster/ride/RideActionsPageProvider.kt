package com.opensab.cluster.ride

import com.opensab.cluster.CuingPage
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.listHelp
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.audio.Cue
import com.opensab.domain.ride.RideController
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.speech.SpeechWord
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * What can be done to the ride [segmentId]: mark where it is, or end it.
 *
 * It is about that ride and no other. The id is fixed by whoever opens the page, in the very press
 * that does it: read any later, a ride closed in between would leave this page waiting for a change
 * that had already happened. With that ride gone the page leaves by itself.
 *
 * What it did is told through [onDone], since this page is gone before it could be heard.
 */
class RideActionsPageProvider(
    private val segmentId: String,
    private val controller: RideController,
    private val copy: ClusterTextResolver,
    private val onDone: (RideNotice) -> Unit,
) : WorkingPage, SpeakingPage, CuingPage {

    override val name: String = "RideActions"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val hidesIdleStrips: Set<PopUpFunction> = setOf(PopUpFunction.RIDE_SUMMARY)

    private val _cues = cueEmitter()
    override val cues: Flow<Cue> = _cues.asSharedFlow()

    private val items: List<RideActionItem> = RideActionItem.entries

    private val cursor = MutableStateFlow(0)

    private val item: RideActionItem get() = items[cursor.value]

    private val isRideGoingOn: Boolean get() = controller.live.value?.segmentId == segmentId

    /** In scripts of their own: with menus kept quiet, one that names a row is not said at all. */
    private val answers = Channel<List<SpeechRequest>>(Channel.CONFLATED)

    override val speech: Flow<List<SpeechRequest>> = merge(rows(), answers.receiveAsFlow())

    private fun rows(): Flow<List<SpeechRequest>> = flow {
        var opening = true
        cursor.collect {
            val row = SpeechRequest(items[it].speech)
            emit(
                if (opening) {
                    listOf(SpeechRequest(SpeechToken.MENU_TITLE, SpeechArg.Word(SpeechWord.MENU_RIDE)), row, listHelp(items.size))
                } else {
                    listOf(row)
                }
            )
            opening = false
        }
    }

    /** The frame says nothing that changes by itself: if it did, the press that confirms would be dropped. */
    override val invalidations: Flow<Unit> = emptyFlow()

    override suspend fun work(): NavigationAction {
        controller.live.first { it?.segmentId != segmentId }
        return NavigationAction.Pop
    }

    override fun render(requestId: Int): ProjectionFrame {
        val upIcon = if (cursor.value > 0) IconId.MENU_ARROW_UP else IconId.IC_NONE
        val downIcon = if (cursor.value < items.lastIndex) IconId.MENU_ARROW_DOWN else IconId.IC_NONE
        return ProjectionFrame.MenuScreen(
            requestId = requestId,
            headerBgColorId = ColorId.GREEN,
            headerText = copy.resolve(ClusterToken.HEADER_RIDE),
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.GREEN_LIGHT,
            upActionIconId = upIcon,
            upActionIconTintColorId = ColorId.PURE_BLACK.takeIf { upIcon != IconId.IC_NONE },
            downActionIconId = downIcon,
            downActionIconTintColorId = ColorId.PURE_BLACK.takeIf { downIcon != IconId.IC_NONE },
            leftActionIconId = IconId.MENU_ARROW_LEFT,
            leftActionIconTintColorId = ColorId.PURE_BLACK,
            rightActionIconId = IconId.MENU_ARROW_RIGHT,
            rightActionIconTintColorId = ColorId.PURE_BLACK,
            contentIconId = item.iconId,
            contentIconTintColorId = ColorId.PURE_WHITE,
            contentTextLine1 = copy.resolve(item.title),
            contentTextColorIdLine1 = ColorId.PURE_WHITE,
            contentTextLine2 = "",
            contentTextColorIdLine2 = null
        )
    }

    /** `SELECT` needs its row on the cluster already, so a double press on the way in ends no ride. */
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
            MirrorAction(
                token = MirrorActionToken.OPEN,
                functionId = FunctionId.SELECT,
                slot = MirrorSlot.PRIMARY,
                commitsHere = true,
                subject = item to segmentId
            ),
            MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT),
            MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        ),
        content = MirrorContent.Items(
            entries = items.map {
                MirrorItem(title = copy.resolve(it.title), icon = it.iconId, accent = ColorId.GREEN, subject = it)
            },
            selectedIndex = cursor.value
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

        FunctionId.SELECT -> onSelect()

        FunctionId.BACK -> NavigationAction.Pop

        FunctionId.MENU -> NavigationAction.Reset

        else -> NavigationAction.None
    }

    private fun onSelect(): NavigationAction {
        if (!isRideGoingOn) return NavigationAction.Pop
        when (item) {
            RideActionItem.MARK_SPOT -> {
                if (!controller.markSpot()) {
                    // Staying is what tells it apart with the voice and the cues off.
                    _cues.tryEmit(Cue.FAILURE)
                    answers.trySend(listOf(SpeechRequest(SpeechToken.RIDE_SPOT_NO_GPS)))
                    return NavigationAction.Invalidate
                }
                onDone(RideNotice.SPOT_MARKED)
            }

            RideActionItem.END_AND_SAVE ->
                onDone(if (controller.endAndSave()) RideNotice.RIDE_ENDED else RideNotice.NOTHING_TO_SAVE)
        }
        return NavigationAction.Pop
    }

    override fun onItemSelected(index: Int): NavigationAction {
        if (index !in items.indices || index == cursor.value) return NavigationAction.None
        moveCursor(index - cursor.value)
        return NavigationAction.Invalidate
    }

    private fun moveCursor(step: Int) {
        val before = cursor.value
        cursor.value = (before + step).coerceIn(0, items.lastIndex)
        _cues.tryEmit(if (cursor.value == before) Cue.EDGE else Cue.MOVE)
    }
}
