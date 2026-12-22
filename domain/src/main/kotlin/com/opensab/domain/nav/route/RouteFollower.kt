package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

enum class RouteStatus {
    /** Not on the route yet: the guidance leads to its start. */
    APPROACHING,
    ON_ROUTE,

    /** The guidance leads back to the route. */
    OFF_ROUTE,

    /** On the route, riding it backwards. */
    WRONG_WAY,

    /** At the end of the route. It lasts while the rider is there: riding away brings the guidance back. */
    ARRIVED,
}

/**
 * Where the next point is. A distance and a bearing, never a turn: the file knows where the line
 * goes, not which junctions the road has.
 *
 * @param bearingDegrees from the rider to the point, clockwise from north.
 * @param toEnd the point is the last one.
 */
data class RouteGuidance(
    val status: RouteStatus,
    val distanceMeters: Double,
    val bearingDegrees: Double,
    val pointName: String? = null,
    val toEnd: Boolean = false,
) {
    override fun toString(): String = "RouteGuidance(status=$status, distanceMeters=$distanceMeters, toEnd=$toEnd)"
}

/** Turns fixes into guidance along one route. Keeps the progress, so it lives as long as the route does. */
interface RouteFollower {
    fun onFix(fix: Fix): RouteGuidance

    companion object {
        fun of(route: GpxRoute): RouteFollower = when {
            route.isTooSmall() -> PlaceFollower(route.points.last(), canArrive = false)
            route.points.all { it.position == route.points.first().position } -> PlaceFollower(route.points.last(), canArrive = true)
            else -> TrackFollower(route)
        }
    }
}

/**
 * Leads to one single place.
 *
 * @param canArrive false for a route too small to follow, which [GpxRouteReader] refuses. If one gets
 * here, it only says where it is: it cannot tell the end from the rest.
 */
private class PlaceFollower(private val place: RoutePoint, private val canArrive: Boolean) : RouteFollower {
    private val arrival = RouteArrival(place.position)

    override fun onFix(fix: Fix): RouteGuidance {
        val status = when {
            !canArrive -> RouteStatus.APPROACHING
            arrival.isThere(fix) -> RouteStatus.ARRIVED
            else -> RouteStatus.ON_ROUTE
        }
        return guidanceTo(status, fix.position, place.position, place.name, toEnd = canArrive)
    }
}

internal fun guidanceTo(status: RouteStatus, from: LatLon, to: LatLon, name: String? = null, toEnd: Boolean = false) =
    RouteGuidance(status, GeoMath.haversineMeters(from, to), GeoMath.bearingDegrees(from, to), name, toEnd)
