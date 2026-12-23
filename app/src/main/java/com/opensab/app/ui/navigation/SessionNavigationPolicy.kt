package com.opensab.app.ui.navigation

/**
 * What the link and a crash alert mean for the navigation, as pure functions over a [TabsState].
 *
 * The root of the bike tab is not something an event changes: it is worked out from the link there is
 * now. An event would wait its turn while another screen covered the one that listens, and arrive
 * after the motorcycle was back.
 */
object SessionNavigationPolicy {

    /**
     * [tabs] with the dashboard at the root of the bike tab while there is a link, and the scan
     * otherwise. What is open over the root stays, and so does the first-run intro.
     */
    fun settle(tabs: TabsState, connected: Boolean): TabsState {
        val root = if (connected) AppRoute.Dashboard else AppRoute.Scan
        return when (tabs.stack(TopLevelTab.MOTO).first()) {
            root -> tabs
            AppRoute.Dashboard, AppRoute.Scan -> tabs.withRoot(TopLevelTab.MOTO, root)
            else -> tabs
        }
    }

    /** Whether the menu of the motorcycle is the screen in front. */
    fun isMenuInFront(tabs: TabsState): Boolean = tabs.current.last() == AppRoute.Dashboard

    /** What a notification asked for, once there is no crash alert in the way. */
    fun due(tabs: TabsState, sosShown: Boolean): OutsideRequest? = tabs.waiting.takeUnless { sosShown }

    /**
     * Whether a notice nobody asked for may come up, which is never over the menu. What a notification asked for goes first, while it
     * waits and while it is in front.
     */
    fun hasRoomForNotice(tabs: TabsState, sosShown: Boolean): Boolean {
        val front = tabs.current.last()
        return !sosShown && !isMenuInFront(tabs) && tabs.waiting == null && front !is AppRoute.RideDetail && front != AppRoute.Maintenance
    }

    /** Whether the first-run question may come up: where a notice may, and only where there is no motorcycle yet. */
    fun hasRoomForQuestion(tabs: TabsState, sosShown: Boolean): Boolean =
        hasRoomForNotice(tabs, sosShown) && tabs.current.last() == AppRoute.Scan

    /** The ride of the card on the bike tab, only from there: the rest of a double tap finds it open already. */
    fun openLastRide(tabs: TabsState, rideId: String): TabsState = when (tabs.current.last()) {
        AppRoute.Scan -> openRide(tabs, rideId)
        else -> tabs
    }

    fun openRide(tabs: TabsState, rideId: String): TabsState =
        tabs.metWith(TopLevelTab.RIDES, AppRoute.RideDetail(rideId))

    fun openMaintenance(tabs: TabsState): TabsState = tabs.metWith(TopLevelTab.SETTINGS, AppRoute.Maintenance)

    /**
     * [route] over whatever [tab] was showing, which is where back leads. It is open once at most: if
     * something covered it, it comes to the front.
     */
    private fun TabsState.metWith(tab: TopLevelTab, route: AppRoute): TabsState =
        copy(active = tab, stacks = stacks + (tab to stack(tab) - route + route), waiting = null)
}
