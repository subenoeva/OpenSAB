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

    /** Whether riding mode is the screen in front, with or without a link. */
    fun isRiding(tabs: TabsState): Boolean = tabs.current.last() == AppRoute.RidingMode

    /** Riding mode, only over the dashboard: the link may be gone by the time the tap gets here. */
    fun openRiding(tabs: TabsState): TabsState =
        if (tabs.current.last() == AppRoute.Dashboard) {
            tabs.copy(stacks = tabs.stacks + (tabs.active to tabs.current + AppRoute.RidingMode))
        } else {
            tabs
        }

    /** What a notification asked for, once neither a crash alert nor riding mode is in the way. */
    fun due(tabs: TabsState, sosShown: Boolean): OutsideRequest? = tabs.waiting.takeUnless { sosShown || isRiding(tabs) }

    /**
     * Whether a notice nobody asked for may come up. What a notification asked for goes first, while it
     * waits and while it is in front.
     */
    fun hasRoomForNotice(tabs: TabsState, sosShown: Boolean): Boolean {
        val front = tabs.current.last()
        return !sosShown && !isRiding(tabs) && tabs.waiting == null && front !is AppRoute.RideDetail && front != AppRoute.Maintenance
    }

    /** Whether the first-run question may come up: where a notice may, and only where there is no motorcycle yet. */
    fun hasRoomForQuestion(tabs: TabsState, sosShown: Boolean): Boolean =
        hasRoomForNotice(tabs, sosShown) && tabs.current.last() == AppRoute.Scan

    /** The ride of the card on the bike tab, only from there: the rest of a double tap finds it open already. */
    fun openLastRide(tabs: TabsState, rideId: String): TabsState = when (tabs.current.last()) {
        AppRoute.Scan, AppRoute.Dashboard -> openRide(tabs, rideId)
        else -> tabs
    }

    /** Whether riding mode may open by itself: where a notice may, and only over a dashboard with nothing on top. */
    fun hasRoomForRiding(tabs: TabsState, sosShown: Boolean): Boolean =
        hasRoomForNotice(tabs, sosShown) && tabs.current.last() == AppRoute.Dashboard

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
