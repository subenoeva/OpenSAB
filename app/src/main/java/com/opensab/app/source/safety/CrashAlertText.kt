package com.opensab.app.source.safety

import android.content.Context
import com.opensab.app.R
import com.opensab.cluster.safety.CrashAlertState

/** What the notification and the alert screen say about a state; one wording for both. */
object CrashAlertText {

    fun title(context: Context, state: CrashAlertState): String = context.getString(
        if (state.isSimulationState()) R.string.crash_alert_title_test else R.string.crash_alert_title
    )

    fun body(context: Context, state: CrashAlertState): String = when (state) {
        is CrashAlertState.Countdown -> context.getString(
            if (state.isSimulation) R.string.crash_alert_countdown_test else R.string.crash_alert_countdown,
            state.secondsRemaining,
        )
        CrashAlertState.SosSending -> context.getString(R.string.crash_alert_sending)
        is CrashAlertState.SosSent -> context.getString(
            if (state.isSimulation) R.string.crash_alert_sent_test else R.string.crash_alert_sent
        )
        CrashAlertState.SosFailed -> context.getString(R.string.crash_alert_failed)
        CrashAlertState.SosRetryPending -> context.getString(R.string.crash_alert_retrying)
        CrashAlertState.SosUnconfirmed -> context.getString(R.string.crash_alert_unconfirmed)
        CrashAlertState.Idle -> ""
    }
}
