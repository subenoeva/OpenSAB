package com.opensab.sab.session.ble

import com.opensab.sab.session.SessionPeerId
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

actual typealias GattId = java.util.UUID
internal actual fun Uuid.platformId() = toJavaUuid()

actual typealias LinkPreparation = DeviceBonder
internal actual suspend fun LinkPreparation.prepare(peer: SessionPeerId, allowPairing: Boolean) =
    ensureBonded(peer.rawPeerId, allowPairing)
