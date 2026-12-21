package com.opensab.app.source.safety

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.opensab.app.R
import com.opensab.app.ui.safety.CrashAlertActivity
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.logging.Log

/** The Android half of [CrashAlertNotifier]. */
class AndroidCrashAlertPoster(context: Context) : CrashAlertNotifier.Poster {

    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)

    override fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.crash_alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        channel.description = context.getString(R.string.crash_alert_channel_desc)
        channel.enableVibration(true)
        manager.createNotificationChannel(channel)
    }

    override fun canPost(): Boolean =
        manager.areNotificationsEnabled() &&
            manager.getNotificationChannelCompat(CHANNEL_ID)?.importance != NotificationManagerCompat.IMPORTANCE_NONE

    /**
     * The full-screen intent is always set. A system that does not let the app use it drops the
     * intent by itself and keeps the notification up as a heads-up one, Cancel included.
     */
    override fun showAlert(state: CrashAlertState) {
        val screen = screenIntent()
        val builder = base(state)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (state.isCancellable) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.crash_alert_cancel),
                cancelIntent(state.isSimulationState()),
            )
        }
        post(ALERT_ID, builder)
    }

    override fun clearAlert() = manager.cancel(ALERT_ID)

    override fun showResult(state: CrashAlertState) = post(RESULT_ID, base(state).setAutoCancel(true))

    override fun openAlertScreen() {
        try {
            context.startActivity(CrashAlertActivity.intent(context))
        } catch (refused: Exception) {
            Log.w(refused, "The crash alert screen could not be opened")
        }
    }

    private fun base(state: CrashAlertState) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_notify_error)
        .setContentTitle(CrashAlertText.title(context, state))
        .setContentText(CrashAlertText.body(context, state))
        .setStyle(NotificationCompat.BigTextStyle().bigText(CrashAlertText.body(context, state)))
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

    private fun post(id: Int, builder: NotificationCompat.Builder) {
        try {
            manager.notify(id, builder.build())
        } catch (denied: SecurityException) {
            Log.w(denied, "Crash notification refused by the system")
        }
    }

    private fun screenIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        ALERT_ID,
        CrashAlertActivity.intent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Extras do not tell two `PendingIntent`s apart; the request code does. */
    private fun cancelIntent(isSimulation: Boolean): PendingIntent = PendingIntent.getBroadcast(
        context,
        if (isSimulation) 1 else 0,
        Intent(context, CrashAlertCancelReceiver::class.java)
            .putExtra(CrashAlertCancelReceiver.EXTRA_SIMULATION, isSimulation)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val CHANNEL_ID = "crash_alert"
        const val ALERT_ID = 1003
        const val RESULT_ID = 1004
    }
}
