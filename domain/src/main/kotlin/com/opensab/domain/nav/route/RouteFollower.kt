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
    FINISHED,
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
)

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
 * here, it only says where it is: it cannot tell when it ends.
 */
private class PlaceFollower(private val place: RoutePoint, private val canArrive: Boolean) : RouteFollower {
    private val arrival = RouteArrival(place.position)

    override fun onFix(fix: Fix): RouteGuidance {
        arrival.onFix(fix, due = canArrive)
        val status = when {
            arrival.finished -> RouteStatus.FINISHED
            canArrive -> RouteStatus.ON_ROUTE
            else -> RouteStatus.APPROACHING
        }
        return guidanceTo(status, fix.position, place.position, place.name, toEnd = canArrive)
    }
}

internal fun guidanceTo(status: RouteStatus, from: LatLon, to: LatLon, name: String? = null, toEnd: Boolean = false) =
    RouteGuidance(status, GeoMath.haversineMeters(from, to), GeoMath.bearingDegrees(from, to), name, toEnd)
