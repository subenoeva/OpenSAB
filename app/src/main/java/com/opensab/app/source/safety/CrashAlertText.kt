package com.opensab.app.source.safety

import android.content.Context
import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.cluster.safety.CrashAlertState

/** What the notification and the alert screen say about a state; one wording for both. */
object CrashAlertText {

    fun title(context: Context, state: CrashAlertState): String = context.getString(titleRes(state))

    fun body(context: Context, state: CrashAlertState): String {
        val text = bodyRes(state) ?: return ""
        return if (state is CrashAlertState.Countdown) context.getString(text, state.secondsRemaining) else context.getString(text)
    }

    @StringRes
    internal fun titleRes(state: CrashAlertState): Int =
        if (state.isSimulationState()) R.string.crash_alert_title_test else R.string.crash_alert_title

    @StringRes
    internal fun bodyRes(state: CrashAlertState): Int? = when (state) {
        is CrashAlertState.Countdown ->
            if (state.isSimulation) R.string.crash_alert_countdown_test else R.string.crash_alert_countdown
        CrashAlertState.SosSending -> R.string.crash_alert_sending
        is CrashAlertState.SosSent -> if (state.isSimulation) R.string.crash_alert_sent_test else R.string.crash_alert_sent
        CrashAlertState.SosFailed -> R.string.crash_alert_failed
        CrashAlertState.SosRetryPending -> R.string.crash_alert_retrying
        CrashAlertState.SosUnconfirmed -> R.string.crash_alert_unconfirmed
        CrashAlertState.Idle -> null
    }
}
