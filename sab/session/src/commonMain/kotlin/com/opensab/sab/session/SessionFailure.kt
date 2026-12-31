package com.opensab.sab.session

import com.opensab.logging.DeviceAlias

/**
 * The connection that failed for good: which motorcycle, who asked for it last and why. It is kept
 * apart from [SabSessionState], which is logged and compared and must not carry an address.
 */
class SessionFailure(
    val macAddress: String,
    val origin: SessionOrigin,
    val cause: Throwable,
    val attempt: SessionAttemptId,
    /**
     * Whether [attempt] had got to be Connected before, so the screen that asked for it stopped following
     * it long ago. False again once somebody else joins the attempt, because they are waiting on it.
     */
    val afterConnected: Boolean = false
) {
    /** The class of the cause and not its message, which can come from anywhere. */
    override fun toString(): String =
        "SessionFailure(${DeviceAlias.of(macAddress)}, origin=$origin, cause=${cause::class.simpleName})"
}
