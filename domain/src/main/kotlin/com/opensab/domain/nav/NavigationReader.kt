package com.opensab.domain.nav

/** Whether a notification of a navigation app is about a route being followed. */
enum class NavigationPresence {
    GUIDING,

    /** The maneuver it gave before, if it did, no longer counts. */
    NOT_GUIDING
}

/**
 * Reads a navigation notification format, with vectors from upstream code or captured notifications.
 */
interface NavigationReader {
    val packageNames: Set<String>
    val arrowDrawables: Set<String>

    /** `false` when the app does not mark its guidance as `category=navigation`: [presence] tells it apart. */
    val postsCategory: Boolean get() = true

    /** Asked before [read], which sees only what is [NavigationPresence.GUIDING]. */
    fun presence(notification: NavigationNotification): NavigationPresence = NavigationPresence.GUIDING

    /** `null` when the notification is not guidance (an empty title, say). */
    fun read(notification: NavigationNotification): NavInstruction?
}
