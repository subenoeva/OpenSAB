package com.opensab.sab.session.ble

import com.opensab.sab.session.SessionPeerId
import kotlin.uuid.Uuid

/** Keep the JVM transport ABI while consuming the common protocol catalog. */
expect class GattId
internal expect fun Uuid.platformId(): GattId

/** Android checks its bond, and makes one only if it is allowed to. Apple resolves a previously selected peripheral. */
expect interface LinkPreparation
internal expect suspend fun LinkPreparation.prepare(peer: SessionPeerId, allowPairing: Boolean = true): Result<Unit>

/** Payload bytes, excluding ATT overhead. Zero disables only that write type. */
data class WriteLimits(val withResponse: Int, val withoutResponse: Int) {
    init { require(withResponse >= 0 && withoutResponse >= 0) }

    fun permits(bytes: Int, response: Boolean): Boolean =
        bytes > 0 && bytes <= (if (response) withResponse else withoutResponse)
}
