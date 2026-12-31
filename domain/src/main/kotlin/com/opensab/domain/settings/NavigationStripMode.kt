package com.opensab.domain.settings

import kotlinx.serialization.Serializable

/** When the next turn is kept in sight under the pages that are not about it. */
@Serializable
enum class NavigationStripMode {
    /** For as long as the guidance. */
    ALWAYS,

    /** For a minute, each time the turn is another one. */
    WHEN_NEEDED,

    /** Never: only the navigation page shows it. */
    OFF
}
