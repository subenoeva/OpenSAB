package com.opensab.domain.nav

interface NavigationLauncher {
    fun launchNavigation(query: String, preferredApp: NavigationApp = NavigationApp.GOOGLE_MAPS): NavigationLaunch
    fun isAppInstalled(app: NavigationApp): Boolean

    /** What keeps [app]'s guidance from reaching the motorcycle right now, or null if nothing known does. */
    fun guidanceBlock(app: NavigationApp = NavigationApp.GOOGLE_MAPS): GuidanceBlock?
}

/** Guidance only arrives as a notification, so either end can cut it while the app keeps guiding on the phone. */
enum class GuidanceBlock {
    /** OpenSAB may not read notifications. */
    NO_NOTIFICATION_ACCESS,

    /** The navigation app may not post them: Android withholds even those of its foreground service. */
    APP_NOTIFICATIONS_OFF
}

/** Whether the route reached the navigation app, and whether the phone was locked when it did. */
sealed interface NavigationLaunch {
    data object NotStarted : NavigationLaunch
    data class Started(val deviceLocked: Boolean) : NavigationLaunch
}
