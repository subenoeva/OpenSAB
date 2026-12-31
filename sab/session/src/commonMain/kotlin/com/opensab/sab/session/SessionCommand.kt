package com.opensab.sab.session

import com.opensab.logging.DeviceAlias

/** An order [SabSessionController] serializes, one at a time, from its own logical thread. */
sealed interface SessionCommand {

    /**
     * [attempt] is null when nobody waits for this one in particular, and the controller names it.
     * With [onlyIfFirst] the order is void once the controller has accepted any other in this process.
     */
    data class Start(
        val macAddress: String,
        val origin: SessionOrigin,
        val startId: Int,
        val attempt: SessionAttemptId? = null,
        val onlyIfFirst: Boolean = false
    ) : SessionCommand {
        override fun toString(): String =
            "Start(${DeviceAlias.of(macAddress)}, origin=$origin, startId=$startId, attempt=$attempt, onlyIfFirst=$onlyIfFirst)"
    }

    /**
     * [confirmedFor] is the session a person was looking at when they confirmed. With one, the order
     * is void for any other session and during an alert; without one it ends whatever there is, which
     * is what a motorcycle that has gone away needs.
     */
    data class Disconnect(
        val origin: SessionOrigin,
        val startId: Int,
        val confirmedFor: SessionAttemptId? = null
    ) : SessionCommand

    /**
     * Gives up on the lost link that [attempt] is getting back. Void once it is back: the session that
     * restored it goes by the same attempt, and nobody asked to end that one.
     */
    data class StopRecovering(
        val origin: SessionOrigin,
        val startId: Int,
        val attempt: SessionAttemptId
    ) : SessionCommand
}
