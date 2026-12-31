package com.opensab.sab.session

/**
 * A resource that lives with one [SabSession]: started once the pipeline connects, in a fixed
 * order, and closed in the reverse order when the session does. The controller registers [onSessionClosing] before invoking
 * [onSessionStarted] so that a partially started participant can release its resources.
 */
interface SessionParticipant {
    val name: String

    /** On the session's confined dispatcher, after the pipeline connects. Launch into [SabSession.scope] only. */
    fun onSessionStarted(session: SabSession)

    /** On the session's confined dispatcher, before its scope is cancelled, in reverse start order. Must not launch. */
    fun onSessionClosing(session: SabSession)

    /**
     * How an interruption went on, for whoever held something back when a session closed with
     * [SabSession.recoveryExpected]. RESTORED comes on the confined dispatcher of the new session, after
     * every [onSessionStarted]. The others come on any thread, one at a time, and GRACE_EXPIRED can come
     * **before** [onSessionClosing] when the lost session is slow to close. Must not call the controller.
     */
    fun onInterruption(outcome: InterruptionOutcome) = Unit
}
