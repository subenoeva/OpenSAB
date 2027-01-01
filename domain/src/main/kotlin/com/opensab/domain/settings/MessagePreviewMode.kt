package com.opensab.domain.settings

import kotlinx.serialization.Serializable

/** What of a new message goes at the bottom of the cluster for a moment. */
@Serializable
enum class MessagePreviewMode {
    OFF,

    /** Who it is from, or which group, and nothing of what it says. */
    SENDER,
    SENDER_AND_TEXT
}

/** What of a new message may go in the band. One that gets a page of its own never does. */
fun AppSettings.messagePreviewInUse(): MessagePreviewMode =
    if (inboundMessageMode == InboundMessageMode.IGNORE) messagePreviewMode else MessagePreviewMode.OFF
