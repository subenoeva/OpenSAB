package com.opensab.app.source.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensab.app.di.ReceiverEntryPoint
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.logging.Log
import dagger.hilt.android.EntryPointAccessors

/**
 * The Cancel button of the crash notification. Not exported: only the app's own `PendingIntent`
 * reaches it.
 *
 * The button of a test carries [EXTRA_SIMULATION] and can only stop a test, so a press that lands
 * just after a real crash took over from it does not stop the real alert.
 */
class CrashAlertCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val controller = EntryPointAccessors
            .fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)
            .crashAlertController()
        val cancelled = controller.cancel(simulationOnly = intent.getBooleanExtra(EXTRA_SIMULATION, false))
        Log.i("Cancel pressed on the crash notification (accepted=%s)", cancelled)
        // The process that posted it may be gone, and with it the alert.
        if (controller.state.value is CrashAlertState.Idle) AndroidCrashAlertPoster(context).clearAlert()
    }

    companion object {
        const val EXTRA_SIMULATION = "com.opensab.extra.CRASH_SIMULATION"
    }
}
