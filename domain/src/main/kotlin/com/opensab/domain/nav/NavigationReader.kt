package com.opensab.domain.nav

/** Whether a notification of a navigation app is about a route being followed. */
enum class NavigationPresence {
    GUIDING,

    /** Paused, or not started: the maneuver it gave before no longer counts. */
    NOT_GUIDING,

    /** Not about the guidance, or a repeat: what is on the cluster stays. */
    NOTHING_NEW
}

/**
 * Reads a navigation notification format, with vectors from upstream code or captured notifications.
 */
interface NavigationReader {
    val packageNames: Set<String>

    /** What the rider knows the apps as. */
    val appNames: List<String>

    /** Empty when the app draws its arrow as it goes and has no drawing to compare with. */
    val arrowDrawables: Set<String>

    /** The app's own strings the reader compares with, found in [NavigationAppView.languages]. */
    val stringNames: Set<String> get() = emptySet()

    /** Asked before [read], which sees only what is [NavigationPresence.GUIDING]. */
    fun presence(notification: NavigationNotification): NavigationPresence = NavigationPresence.GUIDING

    /** `null` when the notification is not guidance (an empty title, say). */
    fun read(notification: NavigationNotification): NavInstruction?
}
