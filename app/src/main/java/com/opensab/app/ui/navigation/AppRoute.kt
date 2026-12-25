package com.opensab.app.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Type-safe navigation routes for AndroidX Navigation 3. */
@Serializable
sealed interface AppRoute : NavKey {

    @Serializable
    data object Scan : AppRoute

    @Serializable
    data object Dashboard : AppRoute

    @Serializable
    data object Settings : AppRoute

    /** Order and visibility of the cluster's root carousel. */
    @Serializable
    data object RootMenuSettings : AppRoute

    /** The recorded sessions; a session's detail is state of the same screen, not a route. */
    @Serializable
    data object Sessions : AppRoute

    @Serializable
    data object Permissions : AppRoute

    /** The setup assistant. Open once at most, and never with a motorcycle linked. */
    @Serializable
    data object Setup : AppRoute

    /** The ride log, root of the rides tab. */
    @Serializable
    data object Rides : AppRoute

    @Serializable
    data class RideDetail(val rideId: String) : AppRoute

    @Serializable
    data object RideStats : AppRoute

    /** Every ride's trace on one map, full screen: the statistics' preview opens it. */
    @Serializable
    data object RideMapAll : AppRoute

    /** Settings › Ride log. */
    @Serializable
    data object RideSettings : AppRoute

    /** Settings › Maintenance. */
    @Serializable
    data object Maintenance : AppRoute

    /** Settings › Backup and import. */
    @Serializable
    data object Backup : AppRoute

    /** Settings › Local AI. */
    @Serializable
    data object AiSettings : AppRoute
}
