package com.opensab.domain.autoconnect

import com.opensab.logging.DeviceAlias

sealed interface AutoConnectDecision {
    /** An ACL connection from a known Honda BTU. */
    data class Connect(val macAddress: String) : AutoConnectDecision {
        override fun toString(): String = "Connect(${DeviceAlias.of(macAddress)})"
    }

    /** An ACL disconnection from the motorcycle of the active session, which may still come back. */
    data class LinkLost(val macAddress: String) : AutoConnectDecision {
        override fun toString(): String = "LinkLost(${DeviceAlias.of(macAddress)})"
    }

    data object Ignore : AutoConnectDecision
}
