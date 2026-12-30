package com.opensab.sab.session.assignment

import com.opensab.sab.protocol.assignment.AssignmentResult

/**
 * The BTU refused handlebar or mode records that a session cannot do without. Not a final failure: a
 * new connection registers them from scratch.
 */
class AssignmentRejectedException(val rejected: List<AssignmentResult>) : Exception(
    "The BTU refused handlebar records: " +
        rejected.joinToString { "requestId=${it.requestId} status=0x${it.rawStatus.toString(16)}" }
)
