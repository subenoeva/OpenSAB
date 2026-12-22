package com.opensab.app.source.maintenance

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.opensab.domain.maintenance.BootTime
import com.opensab.logging.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Inexact and non-waking: the notice waits until the phone is next awake, and needs no permission. */
class AndroidMaintenanceAlarm(private val context: Context) : MaintenanceReminder.Alarm {

    /** The failures travel in the alarm: with a disk that fails, nothing else outlives the process. */
    private fun pending(failures: Int = 0): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, MaintenanceCheckReceiver::class.java).putExtra(MaintenanceCheckReceiver.EXTRA_FAILURES, failures),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun after(delayMillis: Long, failures: Int) {
        context.getSystemService(AlarmManager::class.java)
            ?.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delayMillis, pending(failures))
    }

    override fun at(wallMillis: Long) {
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, wallMillis, pending())
    }

    override fun cancel() {
        context.getSystemService(AlarmManager::class.java)?.cancel(pending())
    }
}

/**
 * Time since the phone started, which setting its clock does not move. A phone that does not count its
 * boots gets a new identity per process, so nothing is trusted across processes there.
 */
class AndroidBootTime(context: Context) : () -> BootTime {

    private val resolver = context.applicationContext.contentResolver
    private val thisProcess = UUID.randomUUID().toString()

    override fun invoke(): BootTime {
        val boots = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)
        return BootTime(if (boots >= 0) "boot-$boots" else thisProcess, SystemClock.elapsedRealtime())
    }
}

/** The alarm's end. Not exported: only the app's own pending intent reaches it. */
class MaintenanceCheckReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun maintenanceReminder(): MaintenanceReminder
        fun applicationScope(): CoroutineScope
    }

    override fun onReceive(context: Context, intent: Intent) {
        val dependencies = EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
        val result = goAsync()
        dependencies.applicationScope().launch {
            try {
                withTimeoutOrNull(TIMEOUT_MILLIS) { dependencies.maintenanceReminder().check(intent.getIntExtra(EXTRA_FAILURES, 0)) }
                    ?: Log.w("Maintenance check ran out of time")
            } catch (failure: Exception) {
                Log.e(failure, "Maintenance check failed")
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        const val EXTRA_FAILURES = "failures"

        /** Under the ten seconds Android gives a broadcast. */
        private const val TIMEOUT_MILLIS = 8_000L
    }
}
