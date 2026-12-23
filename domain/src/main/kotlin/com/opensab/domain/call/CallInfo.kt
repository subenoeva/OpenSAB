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
 * @property answerFailed the rider answered it, every way there is was tried, and it still rings.
 * @property endFailed the rider turned it down or hung it up, and it goes on.
 * @property isKnownById the system says it is one and the same call, whoever its notifications say it is.
 */
data class CallInfo(
    val callerName: String,
    val callerNumber: String,
    val status: CallStatus = CallStatus.IDLE,
    val timestamp: Long = System.currentTimeMillis(),
    val id: Long = 0L,
    val answerFailed: Boolean = false,
    val endFailed: Boolean = false,
    val isKnownById: Boolean = false
) {
    /** Which call this is, in whatever state. A caller that changes makes it another one, unless [isKnownById]. */
    val identity: CallIdentity
        get() = if (isKnownById) CallIdentity(id, "", "") else CallIdentity(id, callerName, callerNumber)

    fun isSameCallAs(other: CallInfo): Boolean = identity == other.identity

    override fun toString(): String = "CallInfo(status=$status, timestamp=$timestamp)"
}

/** To compare, and not to show: it holds who is calling. See [CallInfo.identity]. */
data class CallIdentity(val id: Long, private val callerName: String, private val callerNumber: String) {
    override fun toString(): String = "CallIdentity(id=$id)"
}
