package com.opensab.domain.message

/** Implemented by `AndroidSmsSender` (`:app`). */
interface SmsSender {

    /**
     * `true` only once the telephony layer confirmed the send; `false` on any failure (no SMS
     * capability, permission denied, failure broadcast, timeout).
     */
    suspend fun send(recipientNumber: String, text: String): Boolean

    /**
     * Calls [tryCommit] once just before dispatch and skips the send if it returns false.
     * Implementations that prepare the send separately must override this overload to place
     * the decision after preparation and before the irreversible platform call.
     * Calls [onDispatchRejected] only when the platform definitively rejects a committed send
     * synchronously. Any later outcome (such as a timeout or broadcast failure) leaves the
     * commitment in place.
     *
     * The result separates a send that failed from one nobody can vouch for. By default, a plain
     * `false` after the commitment is [SmsSendResult.UNCERTAIN], because it may be a timeout.
     */
    suspend fun send(
        recipientNumber: String,
        text: String,
        tryCommit: () -> Boolean,
        onDispatchRejected: () -> Unit,
    ): SmsSendResult = when {
        !tryCommit() -> SmsSendResult.FAILED
        send(recipientNumber, text) -> SmsSendResult.SENT
        else -> SmsSendResult.UNCERTAIN
    }

    companion object {
        /**
         * How long the guarded send waits for a verdict. Long, because with poor coverage the platform
         * retries on its own first, and giving up early turns a clear failure into an uncertain one.
         */
        const val GUARDED_RESULT_TIMEOUT_MILLIS = 60_000L
    }
}
