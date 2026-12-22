package com.opensab.sab.session

import java.util.UUID

/**
 * Names one attempt at a connection, from the START that asked for it to the end of the session it
 * opened, retries included. Opaque and never logged as anything but itself.
 *
 * Whoever asks makes the id, before asking: an order travels through the service and is answered by
 * [SabSessions.state], where what is left of the previous attempt can still arrive after it.
 */
@JvmInline
value class SessionAttemptId(val value: String) {
    companion object {
        fun next() = SessionAttemptId(UUID.randomUUID().toString())
    }
}
