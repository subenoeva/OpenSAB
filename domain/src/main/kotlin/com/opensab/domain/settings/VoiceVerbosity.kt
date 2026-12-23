package com.opensab.domain.settings

import kotlinx.serialization.Serializable

@Serializable
enum class VoiceVerbosity {
    /** Nothing is spoken. Earcons still play if enabled: the two switches are independent. */
    NONE,

    /** Essential information only (caller, sender and text, forecast); no button instructions. */
    STANDARD,

    /**
     * Essential information and then what the buttons do on this page
     * (e.g. "Press right to reply, or left to close it."). What a new installation starts with.
     */
    ADVANCED
}
