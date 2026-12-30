package com.opensab.sab.session.crypto

import com.opensab.sab.session.FinalSessionFailure

sealed class SecuritySessionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The BTU is paired and this phone does not hold the key: only resetting the cluster gets past it. */
class NoStoredKeyException(
    message: String = "No stored session key found for this vehicle. Pairing is required."
) : SecuritySessionException(message), FinalSessionFailure

internal class SecureExchangeException(
    message: String = "Secure exchange handshake failed",
    cause: Throwable? = null
) : SecuritySessionException(message, cause)

class KeyValidationException(
    message: String = "Session key validation failed",
    cause: Throwable? = null,
    /** The BTU answered and said no, as opposed to an answer that could not be read at all. */
    val rejected: Boolean = false
) : SecuritySessionException(message, cause)
