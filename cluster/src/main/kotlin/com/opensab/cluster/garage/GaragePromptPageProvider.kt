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
    private val headerLabel: String = "Garage",
    private val openHintLabel: String = "Open?",
    private val openedLabel: String = "Opened",
    private val errorLabel: String = "Error",
    private val uncertainLabel: String = "Check the door",
) : PageProvider {

    override val name: String = "GaragePromptPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val invalidations: Flow<Unit> = redrawOn(controller.activePrompt)

    override fun render(requestId: Int): ProjectionFrame {
        val state = controller.activePrompt.value
        val actionName = state?.action?.name?.ifBlank { headerLabel } ?: headerLabel
        val status = state?.status ?: GaragePromptStatus.WAITING_CONFIRM

        val isSending = status == GaragePromptStatus.SENDING
        val line2 = when (status) {
            GaragePromptStatus.WAITING_CONFIRM -> openHintLabel
            GaragePromptStatus.SENDING -> ""
            GaragePromptStatus.SUCCEEDED -> openedLabel
            GaragePromptStatus.FAILED -> errorLabel
            GaragePromptStatus.UNCERTAIN -> uncertainLabel
        }
        val contentIcon = if (isSending) IconId.LOADING else IconId.IC_NONE

        return ProjectionFrame.LiveScreen(
            requestId = requestId,
            headerBgColorId = ColorId.BLUE,
            headerText = headerLabel,
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.BLUE,
            leftActionIconId = IconId.LIVE_ARROW_LEFT,
            leftActionIconTintColorId = ColorId.PURE_BLACK,
            leftActionContentIconId = IconId.LIVE_CANCEL_ONE_BUTTON,
            leftActionContentIconTintColorId = ColorId.PURE_WHITE,
            leftActionBgColorId = ColorId.BLUE_LIGHT,
            rightActionIconId = if (status == GaragePromptStatus.WAITING_CONFIRM) IconId.LIVE_ARROW_RIGHT else IconId.IC_NONE,
            rightActionIconTintColorId = if (status == GaragePromptStatus.WAITING_CONFIRM) ColorId.PURE_BLACK else null,
            rightActionContentIconId = if (status == GaragePromptStatus.WAITING_CONFIRM) IconId.LIVE_PLAY else null,
            rightActionContentIconTintColorId = if (status == GaragePromptStatus.WAITING_CONFIRM) ColorId.PURE_WHITE else null,
            rightActionBgColorId = if (status == GaragePromptStatus.WAITING_CONFIRM) ColorId.BLUE_LIGHT else null,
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
        val waiting = prompt?.status == GaragePromptStatus.WAITING_CONFIRM
        val subject = prompt?.let { it.action.id to it.promptId }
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
                    purpose = MirrorPurpose.TriggerGarage(prompt?.action?.id.orEmpty()),
                ),
                MirrorAction(
                    token = MirrorActionToken.OPEN_ROOT_MENU,
                    functionId = FunctionId.MENU,
                    slot = MirrorSlot.HEADER,
                    subject = subject,
                ),
            ),
            content = if (controller.activePrompt.value?.status == GaragePromptStatus.SENDING) {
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
