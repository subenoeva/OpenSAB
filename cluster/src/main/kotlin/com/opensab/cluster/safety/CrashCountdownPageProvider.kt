package com.opensab.cluster.safety

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.ResumeBehavior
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
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.flow.Flow

/**
 * Highest-priority interrupt page displayed during an active crash countdown.
 *
 * **Any** handlebar press cancels the countdown immediately, through [CrashInterruptSource], so a
 * conscious rider wearing gloves cannot accidentally fail to abort a false alarm. Respects the
 * `LIVE_SCREEN` wire invariant (`contentIconId = IC_NONE` whenever `contentTextLine2` is non-empty).
 */
class CrashCountdownPageProvider(
    private val controller: CrashAlertController,
    /** Words in memory: nothing the draw waits for, and nothing that can fail in it. */
    private val copy: ReadyClusterText,
) : PageProvider {

    override val name: String = "CrashCountdownPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val invalidations: Flow<Unit> = redrawOn(controller.alert, copy.words)

    override val isOver: Boolean get() = controller.alert.value.state is CrashAlertState.Idle

    /** Nothing may compete with the alert. */
    override val hidesNavigationStrip: Boolean get() = true

    override val hidesIdleStrips: Set<PopUpFunction> = PopUpFunction.IDLE_STRIPS

    override fun render(requestId: Int): ProjectionFrame.LiveScreen = frameOf(requestId, controller.alert.value.state)

    internal fun frameOf(requestId: Int, current: CrashAlertState): ProjectionFrame.LiveScreen = frameOf(requestId, current, copy)

    override fun mirror(): MirrorPage {
        val shown = controller.alert.value
        val frame = frameOf(MIRROR_REQUEST_ID, shown.state)
        return mirrorPageOf(
            pageName = name,
            frame = frame,
            actions = listOf(
                MirrorAction(
                    token = MirrorActionToken.DISMISS,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    aliases = setOf(
                        FunctionId.BACK, FunctionId.PREVIOUS, FunctionId.NEXT, FunctionId.MENU,
                        FunctionId.VOLUME_UP, FunctionId.VOLUME_DOWN, FunctionId.VOLUME_MUTE,
                    ),
                    enabled = shown.state.isCancellable || shown.state.isOutcome,
                    subject = shown.runId,
                    purpose = if (shown.state.isOutcome) MirrorPurpose.DismissCrash else MirrorPurpose.CancelCrash,
                ),
            ),
        ).copy(alertRun = shown.runId)
    }

    /**
     * Nothing. [CrashInterruptSource] takes every press that belongs to an alert as it is received, and
     * a [functionId] alone cannot tell which alert it was pressed on.
     */
    override fun onInput(functionId: FunctionId): NavigationAction = NavigationAction.None

    companion object {
        /** The page for [current], also for whoever shows what it will look like. */
        fun frameOf(requestId: Int, current: CrashAlertState, copy: ClusterTextResolver): ProjectionFrame.LiveScreen {
            val sending = current is CrashAlertState.SosSending
            val (line1, line2) = when (current) {
                is CrashAlertState.Countdown -> copy.resolve(ClusterToken.CRASH_CANCEL) to "${current.secondsRemaining} s"
                CrashAlertState.SosSending -> copy.resolve(ClusterToken.CRASH_SENDING) to ""
                is CrashAlertState.SosSent -> copy.resolve(ClusterToken.CRASH_SENT) to if (current.isSimulation) copy.resolve(ClusterToken.CRASH_TEST) else "OK"
                CrashAlertState.SosFailed -> copy.resolve(ClusterToken.CRASH_FAILED) to ""
                CrashAlertState.SosRetryPending -> copy.resolve(ClusterToken.CRASH_FAILED) to copy.resolve(ClusterToken.CRASH_RETRYING)
                CrashAlertState.SosUnconfirmed -> copy.resolve(ClusterToken.CRASH_UNCONFIRMED) to ""
                CrashAlertState.Idle -> copy.resolve(ClusterToken.CRASH_CANCEL) to ""
            }
            val counting = current is CrashAlertState.Countdown || current is CrashAlertState.Idle

            return ProjectionFrame.LiveScreen(
                requestId = requestId,
                headerBgColorId = ColorId.NEGATIVE,
                headerText = if (counting) copy.resolve(ClusterToken.CRASH_TITLE) else "SOS",
                headerTextColorId = ColorId.PURE_WHITE,
                bodyBgColorId = ColorId.NEGATIVE,
                leftActionIconId = if (sending) IconId.IC_NONE else IconId.LIVE_ARROW_LEFT,
                leftActionIconTintColorId = if (sending) null else ColorId.PURE_BLACK,
                leftActionContentIconId = if (sending) null else IconId.LIVE_CANCEL_ONE_BUTTON,
                leftActionContentIconTintColorId = if (sending) null else ColorId.PURE_WHITE,
                leftActionBgColorId = if (sending) null else ColorId.GREY_DARK,
                rightActionIconId = IconId.IC_NONE,
                rightActionIconTintColorId = null,
                rightActionContentIconId = null,
                rightActionContentIconTintColorId = null,
                rightActionBgColorId = null,
                contentBgColorId = ColorId.GREY_DARK,
                contentIconId = IconId.IC_NONE,
                contentIconTintColorId = null,
                contentTextLine1 = line1,
                contentTextColorIdLine1 = ColorId.PURE_WHITE,
                contentTextLine2 = line2,
                contentTextColorIdLine2 = if (line2.isNotEmpty()) ColorId.PURE_WHITE else null,
            )
        }
    }
}
