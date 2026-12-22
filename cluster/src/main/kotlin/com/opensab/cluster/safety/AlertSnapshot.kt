package com.opensab.cluster.safety

/**
 * Names one run of the crash alert, from its first second to its outcome, retries included. Opaque,
 * and unique across processes too, because a notification can outlive the process that posted it.
 */
@JvmInline
value class AlertRunId(val value: String)

/**
 * A state of the crash alert and the run it belongs to, read together. A surface that offers Cancel
 * keeps the [runId] of what it drew and gives it back to [CrashAlertController.cancelIfCurrent].
 *
 * [runId] is null only when there is no alert.
 */
data class AlertSnapshot(val runId: AlertRunId?, val state: CrashAlertState) {
    companion object {
        val NONE = AlertSnapshot(null, CrashAlertState.Idle)
    }
}
