package com.opensab.sab.protocol.vehicle

import com.opensab.logging.Log

internal actual fun warnUnknownCode(message: String, code: Int) {
    Log.w(message, code)
}
