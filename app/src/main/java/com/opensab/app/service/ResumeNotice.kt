package com.opensab.app.service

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
import com.opensab.logging.Log

/** Says that a motorcycle is there to resume, when Android would not let the app do it by itself. */
class ResumeNotice(private val context: Context) {

    fun show() {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!allowed) {
            Log.i("A motorcycle is there to resume, and there is no permission to say so")
            return
        }
        createConnectionChannel(context)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, SabConnectionService.CHANNEL_ID)
            .setContentTitle(context.getString(R.string.resume_notice_title))
            .setContentText(context.getString(R.string.resume_notice_text))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(TAG, SabConnectionService.NOTIFICATION_ID, notification)
        } catch (denied: SecurityException) {
            // The permission can be revoked after the check.
            Log.w(denied, "The resume notice was refused by the system")
        }
    }

    fun cancel() = NotificationManagerCompat.from(context).cancel(TAG, SabConnectionService.NOTIFICATION_ID)

    private companion object {
        /** Tells it apart from the notification of the service, which has the same id. */
        const val TAG = "resume"
    }
}

/** Of everything said about the connection. Creating it again changes nothing. */
internal fun createConnectionChannel(context: Context) {
    val channel = NotificationChannel(
        SabConnectionService.CHANNEL_ID,
        context.getString(R.string.notification_channel_name),
        NotificationManager.IMPORTANCE_LOW
    ).apply {
        description = context.getString(R.string.notification_channel_desc)
    }
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
}
