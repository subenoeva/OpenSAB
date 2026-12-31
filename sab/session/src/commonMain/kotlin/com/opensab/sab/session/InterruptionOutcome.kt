package com.opensab.sab.session

/** What became of a link that was lost and might come back. */
enum class InterruptionOutcome {
    /** Still away after [LinkRecoveryPolicy.sideEffectGrace]. At most once, and never after the other two. */
    GRACE_EXPIRED,

    /** Another session took its place. */
    RESTORED,

    /** It is over: nobody is trying any more. */
    ENDED
}
