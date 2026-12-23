package com.opensab.sab.session
 
import kotlinx.coroutines.flow.Flow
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
}
