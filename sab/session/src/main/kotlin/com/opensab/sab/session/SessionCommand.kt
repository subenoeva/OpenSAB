package com.opensab.sab.session

import com.opensab.logging.DeviceAlias

/** An order [SabSessionController] serializes, one at a time, from its own logical thread. */
sealed interface SessionCommand {
    data class Start(val macAddress: String, val origin: SessionOrigin, val startId: Int) : SessionCommand {
        override fun toString(): String = "Start(${DeviceAlias.of(macAddress)}, origin=$origin, startId=$startId)"
    }
    data class Disconnect(val origin: SessionOrigin, val startId: Int) : SessionCommand
}
