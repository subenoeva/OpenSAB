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
     * otherwise. What is open over the root stays, except the setup assistant: a link puts it aside.
     */
    fun settle(kept: TabsState, connected: Boolean): TabsState {
        val tabs = if (connected) kept.withoutSetup() else kept
        val root = if (connected) AppRoute.Dashboard else AppRoute.Scan
        return when (tabs.stack(TopLevelTab.MOTO).first()) {
            root -> tabs
            AppRoute.Dashboard, AppRoute.Scan -> tabs.withRoot(TopLevelTab.MOTO, root)
            else -> tabs
        }
    }

    /** The assistant over the active tab, and nowhere else. */
    fun openSetup(tabs: TabsState): TabsState =
        tabs.withoutSetup().let { it.copy(stacks = it.stacks + (it.active to it.current + AppRoute.Setup)) }

    /** [tabs] as they are restored when it is no moment for the assistant. Its step is kept for when it is opened again. */
    fun putSetupAside(tabs: TabsState): TabsState = tabs.withoutSetup()

    /** With what was open over it gone too. It is never a root, so no stack is left empty. */
    private fun TabsState.withoutSetup(): TabsState =
        if (!isSetupOpen(this)) this else copy(stacks = stacks.mapValues { (_, stack) -> stack.takeWhile { it != AppRoute.Setup } })

    /** Also with something open over it. */
    fun isSetupOpen(tabs: TabsState): Boolean = tabs.stacks.values.any { AppRoute.Setup in it }

    /** Whether the menu of the motorcycle is the screen in front. */
    fun isMenuInFront(tabs: TabsState): Boolean = tabs.current.last() == AppRoute.Dashboard

    /** What a notification asked for, once there is no crash alert in the way. */
    fun due(tabs: TabsState, sosShown: Boolean): OutsideRequest? = tabs.waiting.takeUnless { sosShown }

    /**
     * Whether a notice nobody asked for may come up, which is never over the menu nor over the setup assistant. What a notification asked for goes first, while it
     * waits and while it is in front.
     */
    fun hasRoomForNotice(tabs: TabsState, sosShown: Boolean): Boolean {
        val front = tabs.current.last()
        return !sosShown && !isMenuInFront(tabs) && front != AppRoute.Setup && tabs.waiting == null && front !is AppRoute.RideDetail && front != AppRoute.Maintenance
    }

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
