package com.opensab.domain.call

enum class CallStatus {
    IDLE,
    RINGING,
    ACTIVE,
    DISCONNECTED
}

/**
 * @property id tells one call from the next, even if the same person calls twice or the dialler uses
 *   one notification for both. Given by [DefaultCallManager], which gives a new one when in doubt.
 */
data class CallInfo(
    val callerName: String,
    val callerNumber: String,
    val status: CallStatus = CallStatus.IDLE,
    val timestamp: Long = System.currentTimeMillis(),
    val id: Long = 0L
) {
    /** Whether [other] is this call, in whatever state. A caller that changes makes it another one. */
    fun isSameCallAs(other: CallInfo): Boolean =
        id == other.id && callerName == other.callerName && callerNumber == other.callerNumber
}
