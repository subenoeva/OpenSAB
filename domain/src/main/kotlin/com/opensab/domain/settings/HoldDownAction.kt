package com.opensab.domain.settings

import kotlinx.serialization.Serializable

/** What a long press of ▼ on the handlebar does (the cluster reports it as its mute key). */
@Serializable
enum class HoldDownAction {
    /** The mounted page decides, which on most pages is [AppSettings.muteAction]. */
    MUTE,

    /** Opens the garage actions. It never fires one: that takes a second, deliberate press. */
    GARAGE,

    /** Jumps between the music and the navigation pages. */
    SWITCH_MUSIC_NAVIGATION
}
