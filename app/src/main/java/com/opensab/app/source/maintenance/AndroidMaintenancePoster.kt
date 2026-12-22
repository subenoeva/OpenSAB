package com.opensab.app.source.maintenance

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.opensab.app.MainActivity
import com.opensab.app.R
import com.opensab.app.ui.maintenance.labelRes
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.logging.Log

/** Android adapter of [MaintenanceReminder]: a quiet channel and one notice per bike. */
class AndroidMaintenancePoster(private val context: Context) : MaintenanceReminder.Poster {

    override fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                MaintenanceReminder.CHANNEL_ID,
                context.getString(R.string.maintenance_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            channel.description = context.getString(R.string.maintenance_channel_desc)
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    override fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun post(address: String, bikeName: String, tasks: Map<MaintenanceKind, MaintenanceLevel>): Boolean {
        val open = Intent(context, MainActivity::class.java)
            .putExtra(MaintenanceReminder.EXTRA_OPEN_MAINTENANCE, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val lines = tasks.entries.sortedByDescending { it.value }.map { (kind, level) ->
            val wording = if (level == MaintenanceLevel.DUE) R.string.maintenance_notice_due else R.string.maintenance_notice_soon
            context.getString(wording, context.getString(kind.labelRes()))
        }
        val notification = NotificationCompat.Builder(context, MaintenanceReminder.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle(context.getString(R.string.maintenance_notice_title, bikeName))
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(TAG, address.hashCode(), notification)
            true
        } catch (denied: SecurityException) {
            // The permission can be revoked between canPost() and here.
            Log.w(denied, "Maintenance notice refused by the system")
            false
        }
    }

    override fun cancel(address: String): Boolean {
        val id = address.hashCode()
        val up = context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty().any { it.tag == TAG && it.id == id }
        NotificationManagerCompat.from(context).cancel(TAG, id)
        return up
    }

    private companion object {
        const val TAG = "maintenance"
        const val REQUEST_CODE = 1003
    }
}
