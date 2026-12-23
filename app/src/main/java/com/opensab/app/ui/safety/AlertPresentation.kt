package com.opensab.app.ui.safety

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.app.source.safety.CrashAlertText
import com.opensab.app.ui.riding.RidingStage
import com.opensab.app.ui.riding.ridingStageOf
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.session.SabSessionState

/** The only button there can be, by what it does. */
internal enum class AlertButton(@StringRes val label: Int) {
    CANCEL_SOS(R.string.crash_alert_cancel_sos),
    CANCEL_TEST(R.string.crash_alert_cancel_test),

    /** Puts the outcome away. There is nothing left to cancel by then. */
    DISMISS(R.string.crash_alert_dismiss),
}

/** What the screen of an alert shows. The seconds are the controller's: nothing here counts. */
internal data class AlertPresentation(
    val runId: AlertRunId,
    @StringRes val title: Int,
    @StringRes val body: Int,
    val seconds: Int?,
    val button: AlertButton?,
    val offersHandlebar: Boolean,
)

/** Null when there is no alert. [handlebarHeard] as in [isHandlebarHeard]. */
internal fun AlertSnapshot.presentation(handlebarHeard: Boolean): AlertPresentation? {
    return AlertPresentation(
        runId = runId ?: return null,
        title = CrashAlertText.titleRes(state),
        body = CrashAlertText.bodyRes(state) ?: return null,
        seconds = (state as? CrashAlertState.Countdown)?.secondsRemaining,
        button = when {
            state.isCancellable -> if (state.isSimulationState()) AlertButton.CANCEL_TEST else AlertButton.CANCEL_SOS
            state.isOutcome -> AlertButton.DISMISS
            else -> null
        },
        offersHandlebar = handlebarHeard && state.isCancellable,
    )
}

/**
 * Whether to tell the rider that the handlebar cancels too. A press is taken whenever it arrives, but
 * it is only known to arrive while the motorcycle shows our pages.
 */
internal fun isHandlebarHeard(session: SabSessionState, mirror: MirrorState): Boolean =
    ridingStageOf(session, mirror) is RidingStage.Live
