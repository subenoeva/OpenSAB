package com.opensab.sab.protocol.assignment

/**
 * Outcome of one full assignment sequence, so the caller decides what a partial registration means
 * without re-reading the log.
 */
data class AssignmentReport(
    val written: Int,
    val accepted: Int,
    val rejected: List<AssignmentResult>,
    val timedOut: List<Int>,
    /** The functions a session needs that the BTU never confirmed nor refused. */
    val unconfirmedEssentials: List<FunctionId> = emptyList(),
    /** Writes beyond the first one of each record. */
    val resent: Int = 0,
    /** Whether the batch had to stop waiting in full for each answer. */
    val degraded: Boolean = false
) {
    val isClean: Boolean get() = rejected.isEmpty() && timedOut.isEmpty()
}
