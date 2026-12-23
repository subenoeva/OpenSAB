// SPDX-License-Identifier: GPL-3.0-or-later
// With an additional permission under section 7 for the Apple App Store: see APP-STORE-PERMISSION.md

package com.opensab.sab.protocol.assignment

/**
 * Outcome of one full assignment sequence, so the caller decides what a partial registration means
 * without re-reading the log.
 */
data class AssignmentReport(
    val written: Int,
    val accepted: Int,
    val rejected: List<AssignmentResult>,
    val timedOut: List<Int>
) {
    val isClean: Boolean get() = rejected.isEmpty() && timedOut.isEmpty()
}
