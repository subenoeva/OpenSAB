package com.opensab.app.source.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensab.app.di.ReceiverEntryPoint
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.logging.Log
import dagger.hilt.android.EntryPointAccessors

/**
 * The Cancel button of the crash notification. Not exported: only the app's own `PendingIntent`
 * reaches it.
 *
 * The button names the alert it was drawn for in [EXTRA_RUN_ID] and reaches no other, whether it was
 * pressed late or the notification was left behind by an earlier process. The button of a test also
 * carries [EXTRA_SIMULATION] and can only stop a test.
 */
class CrashAlertCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val controller = EntryPointAccessors
            .fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
            .crashAlertController()
        val cancelled = cancelFromNotification(
            controller,
            runId = intent.getStringExtra(EXTRA_RUN_ID),
            isSimulation = intent.getBooleanExtra(EXTRA_SIMULATION, false),
        )
        Log.i("Cancel pressed on the crash notification (accepted=%s)", cancelled)
        // The process that posted it may be gone, and with it the alert.
        if (controller.state.value is CrashAlertState.Idle) AndroidCrashAlertPoster(context).clearAlert()
    }

    companion object {
        const val ACTION_CANCEL = "com.opensab.action.CANCEL_CRASH_ALERT"
        const val EXTRA_RUN_ID = "com.opensab.extra.CRASH_RUN_ID"
        const val EXTRA_SIMULATION = "com.opensab.extra.CRASH_SIMULATION"
    }
}

/** False, and nothing cancelled, for a button that does not say which alert it belongs to. */
internal fun cancelFromNotification(controller: CrashAlertController, runId: String?, isSimulation: Boolean): Boolean =
    runId != null && controller.cancelIfCurrent(AlertRunId(runId), simulationOnly = isSimulation)
