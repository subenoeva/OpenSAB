package com.opensab.app.source.music

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * **Owner of whether Android has the notification listener connected**, and the only one that asks for
 * it back. Without the listener there are no calls, messages, guidance or media, and some makes let go
 * of it while the permission stays on.
 *
 * Android gets [SETTLE] to connect it by itself, which it often does. Only then is it asked, once, and
 * never twice within [MIN_GAP]: a listener that will not hold is not a reason to keep asking.
 */
class NotificationListenerLink(
    private val isGranted: () -> Boolean,
    private val requestRebind: () -> Unit,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long,
) {
    private var connected: Any? = null
    private var pending: Job? = null
    private var lastAskMillis: Long? = null

    /** @param listener the service instance: an old one may say goodbye after the new one is in. */
    @Synchronized
    fun onConnected(listener: Any) {
        connected = listener
        pending?.cancel()
        pending = null
    }

    @Synchronized
    fun onDisconnected(listener: Any) {
        if (connected !== listener) return
        connected = null
        ensureConnected()
    }

    /** A session is starting, and it needs the listener. */
    @Synchronized
    fun ensureConnected() {
        if (connected != null || pending != null) return
        val sinceLast = lastAskMillis?.let { (nowMillis() - it).milliseconds } ?: Duration.INFINITE
        pending = scope.launch {
            delay(maxOf(SETTLE, MIN_GAP - sinceLast))
            if (isStillMissing()) ask()
        }
    }

    @Synchronized
    private fun isStillMissing(): Boolean {
        if (connected != null) return false
        pending = null
        if (!isGranted()) return false
        lastAskMillis = nowMillis()
        return true
    }

    private fun ask() {
        Log.i("Notification listener missing with its permission on: asking Android to connect it")
        try {
            requestRebind()
        } catch (e: Exception) {
            Log.w("Android refused to connect the notification listener (%s)", e.javaClass.simpleName)
        }
    }

    internal companion object {
        val SETTLE = 15.seconds
        val MIN_GAP = 5.minutes
    }
}

/**
 * Android only connects on request a listener that was let go on request, so where an app may ask for
 * that from outside the service (Android 14) both go together. Before that only the second half exists.
 */
internal fun Context.requestListenerRebind() {
    val listener = ComponentName(this, OpenSabNotificationListenerService::class.java)
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            NotificationListenerService.requestUnbind(listener)
        }
    } finally {
        NotificationListenerService.requestRebind(listener)
    }
}
