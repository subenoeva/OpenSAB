package com.opensab.cluster.garage

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.Flow

/**
 * Interrupt page mounted when the rider approaches a configured garage geofence.
 *
 * Pressing `SELECT` fires the webhook; pressing `BACK` or `PREVIOUS` dismisses immediately.
 * Respects the `LIVE_SCREEN` wire invariant: never sets both `contentIconId != IC_NONE` and a
 * non-empty `contentTextLine2` in the same frame.
 */
class GaragePromptPageProvider(
    private val controller: GaragePromptController,
    /**
     * Words in memory, which change only together with a redraw: a SELECT is held against what the page
     * says now, and a language read at that moment would never match what the rider was reading.
     */
    private val copy: ReadyClusterText,
) : PageProvider {

    override val name: String = "GaragePromptPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val invalidations: Flow<Unit> = redrawOn(controller.activePrompt, copy.words)

    override fun render(requestId: Int): ProjectionFrame {
        val state = controller.activePrompt.value
        val header = copy.resolve(ClusterToken.HEADER_GARAGE)
        val actionName = state?.action?.name?.ifBlank { header } ?: header
        val status = state?.status ?: GarageStatus.READY

        val isSending = status == GarageStatus.SENDING
        val line2 = when (status) {
            GarageStatus.READY -> copy.resolve(ClusterToken.GARAGE_OPEN)
            GarageStatus.SENDING -> ""
            GarageStatus.DONE -> copy.resolve(ClusterToken.GARAGE_DONE)
            GarageStatus.INVALID, GarageStatus.NOT_SENT, GarageStatus.REFUSED -> copy.resolve(ClusterToken.GARAGE_FAILED)
            GarageStatus.UNCERTAIN -> copy.resolve(ClusterToken.GARAGE_UNCERTAIN)
        }
        val contentIcon = if (isSending) IconId.LOADING else IconId.IC_NONE

        return ProjectionFrame.LiveScreen(
            requestId = requestId,
            headerBgColorId = ColorId.BLUE,
            headerText = header,
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.BLUE,
            leftActionIconId = IconId.LIVE_ARROW_LEFT,
            leftActionIconTintColorId = ColorId.PURE_BLACK,
            leftActionContentIconId = IconId.LIVE_CANCEL_ONE_BUTTON,
            leftActionContentIconTintColorId = ColorId.PURE_WHITE,
            leftActionBgColorId = ColorId.BLUE_LIGHT,
            rightActionIconId = if (status == GarageStatus.READY) IconId.LIVE_ARROW_RIGHT else IconId.IC_NONE,
            rightActionIconTintColorId = if (status == GarageStatus.READY) ColorId.PURE_BLACK else null,
            rightActionContentIconId = if (status == GarageStatus.READY) IconId.LIVE_PLAY else null,
            rightActionContentIconTintColorId = if (status == GarageStatus.READY) ColorId.PURE_WHITE else null,
            rightActionBgColorId = if (status == GarageStatus.READY) ColorId.BLUE_LIGHT else null,
            contentBgColorId = ColorId.BLUE_DARK,
            contentIconId = contentIcon,
            contentIconTintColorId = if (isSending) ColorId.PURE_WHITE else null,
            contentTextLine1 = actionName,
            contentTextColorIdLine1 = ColorId.PURE_WHITE,
            contentTextLine2 = line2,
            contentTextColorIdLine2 = if (line2.isNotEmpty()) ColorId.PURE_WHITE else null,
        )
    }

    override fun mirror(): MirrorPage {
        val prompt = controller.activePrompt.value
        val waiting = prompt?.status == GarageStatus.READY
        val subject = prompt?.reference
        return mirrorPageOf(
            pageName = name,
            frame = render(MIRROR_REQUEST_ID),
            actions = listOf(
                MirrorAction(
                    token = MirrorActionToken.DISMISS,
                    functionId = FunctionId.BACK,
                    slot = MirrorSlot.LEFT,
                    aliases = setOf(FunctionId.PREVIOUS),
                    subject = subject,
                ),
                MirrorAction(
                    token = MirrorActionToken.OPEN,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    enabled = waiting,
                    commitsHere = true,
                    subject = subject,
                    purpose = MirrorPurpose.TriggerGarage(prompt?.reference),
                ),
                MirrorAction(
                    token = MirrorActionToken.OPEN_ROOT_MENU,
                    functionId = FunctionId.MENU,
                    slot = MirrorSlot.HEADER,
                    subject = subject,
                ),
            ),
            content = if (controller.activePrompt.value?.status == GarageStatus.SENDING) {
                MirrorContent.Busy
            } else {
                MirrorContent.Lines
            },
        )
    }

    override fun onInput(functionId: FunctionId): NavigationAction = when (functionId) {
        FunctionId.SELECT -> {
            controller.confirm()
            NavigationAction.None
        }
        FunctionId.BACK, FunctionId.PREVIOUS -> {
            controller.dismiss()
            NavigationAction.Pop
        }
        FunctionId.MENU -> {
            controller.dismiss()
            NavigationAction.Reset
        }
        else -> NavigationAction.None
    }
}
