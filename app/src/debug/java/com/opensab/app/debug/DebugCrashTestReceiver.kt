package com.opensab.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensab.cluster.safety.CrashAlertController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Starts the crash alert test over whatever screen is up, which Settings can only do over itself. It is
 * always a test, so it never sends an SMS.
 */
@AndroidEntryPoint
class DebugCrashTestReceiver : BroadcastReceiver() {

    @Inject
    lateinit var controller: CrashAlertController

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_CRASH_TEST) controller.startCountdown(isSimulation = true)
    }

    companion object {
        const val ACTION_CRASH_TEST = "com.opensab.debug.CRASH_TEST"
    }
}
