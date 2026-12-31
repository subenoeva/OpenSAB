package com.opensab.sab.session
 
import com.opensab.logging.DeviceAlias
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Read-only view of the one live session's state — the state [SabSessionController] owns. */
interface SabSessions {
    val state: StateFlow<SabSessionState>

    /**
     * Each attempt that ended without failing: another one took its place, somebody disconnected it or
     * its link was lost. [state] cannot tell, because by then it can be about the next one. A failure is
     * only told by [SabSessionState.Error]. Empty where nothing ends that way.
     */
    val abandoned: Flow<SessionAttemptId> get() = emptyFlow()

    /**
     * The last connection that failed for good, until something replaces it: a START that opens a
     * session, a connection or [dismissFailure]. It is set before [state] says [SabSessionState.Error].
     * Always null where nobody publishes it.
     */
    val failure: StateFlow<SessionFailure?> get() = NO_FAILURE

    /** Forgets [failure] if it is still the one of [attempt]. */
    fun dismissFailure(attempt: SessionAttemptId) = Unit

    /** The session whose link is up. Null while it is being recovered. */
    val activeLink: ActiveLink? get() = null

    /** Every end, one each and in order, told before [state] shows it and also when [state] does not change. */
    val ends: SharedFlow<SessionEnd> get() = NO_ENDS

    /** The phone says the link of [link] is gone. Void once that session is over, whatever took its place. */
    fun reportLinkLost(link: ActiveLink) = Unit

    /** Whether the lost link of [macAddress] is being recovered. */
    fun isRecovering(macAddress: String): Boolean = false

    /** The phone says [macAddress] is linked. True if a recovery took it from there; false asks for a START. */
    suspend fun reportLinkPresent(macAddress: String): Boolean = false
}

/** The live session that got to be Connected. Its [sessionId] never comes back, unlike its attempt. */
data class ActiveLink(val macAddress: String, val sessionId: Long) {
    override fun toString(): String = "ActiveLink(${DeviceAlias.of(macAddress)}, session #$sessionId)"
}

/** [sessionId] is the last session of the attempt, so it only grows: it orders the ends and names each one. */
data class SessionEnd(val sessionId: Long, val macAddress: String, val cause: SessionEndCause) {
    override fun toString(): String = "SessionEnd(${DeviceAlias.of(macAddress)}, session #$sessionId, $cause)"
}

enum class SessionEndCause {
    /** Somebody disconnected it. */
    REQUESTED,

    /** The link was lost and did not come back. */
    LINK_LOST,
    FAILED,

    /** Another motorcycle took its place. */
    REPLACED,
    SHUTDOWN
}

private val NO_ENDS: SharedFlow<SessionEnd> = MutableSharedFlow()
private val NO_FAILURE: StateFlow<SessionFailure?> = MutableStateFlow(null)
