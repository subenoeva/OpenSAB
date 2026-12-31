package com.opensab.app.service

import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionCommand
import com.opensab.sab.session.SessionOrigin

/**
 * Pure decoding of what [SabConnectionService.onStartCommand] receives, so the service does
 * nothing that cannot be tested here.
 */
object SessionIntents {

    fun decode(
        action: String?,
        macAddress: String?,
        origin: String?,
        startId: Int,
        attempt: String? = null,
        onlyIfFirst: Boolean = false
    ): SessionCommand? {
        val attemptId = attempt?.let(::SessionAttemptId)
        val decodedOrigin = origin?.let { raw ->
            runCatching { SessionOrigin.valueOf(raw) }.getOrNull()
        } ?: SessionOrigin.RECEIVER

        return when (action) {
            SabConnectionService.ACTION_START_CONNECT -> {
                if (macAddress == null) null
                else SessionCommand.Start(macAddress, decodedOrigin, startId, attemptId, onlyIfFirst)
            }
            SabConnectionService.ACTION_DISCONNECT -> SessionCommand.Disconnect(decodedOrigin, startId, attemptId)
            SabConnectionService.ACTION_STOP_RECOVERING -> attemptId?.let { SessionCommand.StopRecovering(decodedOrigin, startId, it) }
            else -> null
        }
    }
}

internal class SessionForeground {
    private var latestStart = 0
    private var latestDelivered = 0

    /** Every `onStartCommand`, whatever it asked for: `stopSelf` ignores any id but the last one. */
    fun delivered(startId: Int) {
        latestDelivered = maxOf(latestDelivered, startId)
    }

    fun start(startId: Int, requested: String, connected: String?): Boolean {
        latestStart = maxOf(latestStart, startId)
        return requested.equals(connected, ignoreCase = true)
    }

    fun canStop(startId: Int): Boolean = startId >= latestStart

    /** The id that really stops the service once the session command [idleStartId] left it idle, or null. */
    fun stopId(idleStartId: Int): Int? = if (canStop(idleStartId)) maxOf(idleStartId, latestDelivered) else null
}
