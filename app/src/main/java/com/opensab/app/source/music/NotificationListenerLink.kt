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
    private val nowMillis: () -> Long,
) {
    /** Held for a whole request, so a listener never connects in the middle of one. Taken before [state]. */
    private val asking = Any()

    /** Held only to read and write what follows: a session that starts waits for nothing else. */
    private val state = Any()
    private var connected: Any? = null
    private var pending: Job? = null
    private var lastAskMillis: Long? = null

    /** @param listener the service instance: an old one may say goodbye after the new one is in. */
    fun onConnected(listener: Any) = synchronized(asking) {
        synchronized(state) {
            connected = listener
            pending?.cancel()
            pending = null
        }
    }

    fun onDisconnected(listener: Any) = synchronized(state) {
        if (connected !== listener) return
        connected = null
        ensureConnected()
    }

    /** A session is starting, and it needs the listener. */
    fun ensureConnected() = synchronized(state) {
        if (connected != null || pending != null) return
        val sinceLast = lastAskMillis?.let { (nowMillis() - it).milliseconds } ?: Duration.INFINITE
        pending = scope.launch {
            delay(maxOf(SETTLE, MIN_GAP - sinceLast))
            val granted = isGranted()
            synchronized(asking) {
                if (finish(coroutineContext.job, granted)) ask()
            }
        }
    }

    /** Whether [wait] is still the one that counts, and ends in a request. */
    private fun finish(wait: Job, granted: Boolean): Boolean = synchronized(state) {
        if (pending !== wait) return false
        pending = null
        if (granted) lastAskMillis = nowMillis()
        granted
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
