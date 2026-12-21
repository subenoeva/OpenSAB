package com.opensab.app.source.maintenance

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensab.logging.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Inexact and non-waking: the notice waits until the phone is next awake, and needs no permission. */
class AndroidMaintenanceAlarm(private val context: Context) : MaintenanceReminder.Alarm {

    private val pending: PendingIntent
        get() = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, MaintenanceCheckReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    override fun set(atMillis: Long) {
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, atMillis, pending)
    }

    override fun cancel() {
        context.getSystemService(AlarmManager::class.java)?.cancel(pending)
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
                withTimeoutOrNull(TIMEOUT_MILLIS) { dependencies.maintenanceReminder().check() }
                    ?: Log.w("Maintenance check ran out of time")
            } catch (failure: Exception) {
                Log.e(failure, "Maintenance check failed")
            } finally {
                result.finish()
            }
        }
    }

    private companion object {
        /** Under the ten seconds Android gives a broadcast. */
        const val TIMEOUT_MILLIS = 8_000L
    }
}
