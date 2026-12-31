package com.opensab.app.source.music

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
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
    /** Android has just connected the listener, which is also how it wakes a process that died. */
    private val onLinked: () -> Unit = {},
    private val nowMillis: () -> Long,
) {
    private var connected: Any? = null
    private var pending: Job? = null
    private var lastAskMillis: Long? = null

    // The lock is never held while the system is called: a connection arrives on the main thread. One that
    // comes in the middle of a request is not disturbed by it.

    /** @param listener the service instance: an old one may say goodbye after the new one is in. */
    fun onConnected(listener: Any) {
        synchronized(this) {
            connected = listener
            pending?.cancel()
            pending = null
        }
        onLinked()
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
            if (finish(coroutineContext.job, canAsk())) ask()
        }
    }

    /** Whether [wait] is still the one that counts, and ends in a request. */
    @Synchronized
    private fun finish(wait: Job, granted: Boolean): Boolean {
        if (pending !== wait) return false
        pending = null
        if (granted) lastAskMillis = nowMillis()
        return granted
    }

    private fun canAsk(): Boolean = try {
        isGranted()
    } catch (e: Exception) {
        Log.w("Notification access could not be read (%s)", e.javaClass.simpleName)
        false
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
 * Never lets go of the listener: with one that Android has connected meanwhile, this does nothing.
 * Nor does it with one that Android gave up on by itself, only with one that was let go on request.
 */
internal fun Context.requestListenerRebind() =
    NotificationListenerService.requestRebind(ComponentName(this, OpenSabNotificationListenerService::class.java))
