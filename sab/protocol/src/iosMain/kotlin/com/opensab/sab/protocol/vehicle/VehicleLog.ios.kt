package com.opensab.sab.protocol.vehicle

// The iOS app controls diagnostic collection. Never emit vehicle data to the system log.
internal actual fun warnUnknownCode(message: String, code: Int) = Unit
