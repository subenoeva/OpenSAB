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
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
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
        val again = NotificationChannel(
            AGAIN_CHANNEL_ID,
            context.getString(R.string.crash_alert_again_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        again.description = context.getString(R.string.crash_alert_again_channel_desc)
        again.setSound(null, null)
        again.enableVibration(false)
        manager.createNotificationChannel(again)
    }

    override fun canPost(): Boolean =
        manager.areNotificationsEnabled() &&
            manager.getNotificationChannelCompat(CHANNEL_ID)?.importance != NotificationManagerCompat.IMPORTANCE_NONE

    /**
     * The full-screen intent is always set. A system that does not let the app use it drops the
     * intent by itself and keeps the notification up as a heads-up one, Cancel included.
     */
    override fun showAlert(alert: AlertSnapshot, again: Boolean) {
        val state = alert.state
        val screen = screenIntent()
        val builder = base(state, if (again) againChannel() else CHANNEL_ID)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        val runId = alert.runId
        if (runId != null && state.isCancellable) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.crash_alert_cancel),
                cancelIntent(runId, state.isSimulationState()),
            )
        }
        post(ALERT_ID, builder)
    }

    override fun clearAlert() = manager.cancel(ALERT_ID)

    override fun showResult(state: CrashAlertState, quietly: Boolean) = post(RESULT_ID, base(state).setAutoCancel(true).setSilent(quietly))

    override fun openAlertScreen() {
        try {
            context.startActivity(CrashAlertActivity.intent(context))
        } catch (refused: Exception) {
            Log.w(refused, "The crash alert screen could not be opened")
        }
    }

    /**
     * Silencing the notification itself would also keep it from being drawn on top, so it is the channel
     * that has no sound. One the rider has turned down does not do: a repeated sound is the lesser evil.
     */
    private fun againChannel(): String {
        val urgent = manager.getNotificationChannelCompat(AGAIN_CHANNEL_ID)?.importance
            ?.let { it >= NotificationManagerCompat.IMPORTANCE_HIGH } == true
        return if (urgent && canPost()) AGAIN_CHANNEL_ID else CHANNEL_ID
    }

    private fun base(state: CrashAlertState, channel: String = CHANNEL_ID) = NotificationCompat.Builder(context, channel)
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

    /**
     * One per alert, and the same one through its ticks. Extras do not tell two `PendingIntent`s
     * apart, so the run goes in the action too: otherwise updating the intent of a new alert would
     * hand its identity to a button drawn for the one before.
     */
    internal fun cancelIntent(runId: AlertRunId, isSimulation: Boolean): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, CrashAlertCancelReceiver::class.java)
            .setAction("${CrashAlertCancelReceiver.ACTION_CANCEL}.${runId.value}")
            .putExtra(CrashAlertCancelReceiver.EXTRA_RUN_ID, runId.value)
            .putExtra(CrashAlertCancelReceiver.EXTRA_SIMULATION, isSimulation)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val CHANNEL_ID = "crash_alert"
        const val AGAIN_CHANNEL_ID = "crash_alert_again"
        const val ALERT_ID = 1003
        const val RESULT_ID = 1004
    }
}
