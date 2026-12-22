package com.opensab.domain.message

/** What is known about an SMS once the sender stops waiting. */
enum class SmsSendResult {
    /** The telephony layer confirmed every part. */
    SENT,

    /** Nothing left the phone: the send was refused, or every part came back as failed. */
    FAILED,

    /** No verdict in time, or only some parts left. The recipient may have received it. */
    UNCERTAIN
}
