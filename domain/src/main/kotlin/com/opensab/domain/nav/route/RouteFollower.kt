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
            route.isTooSmall() -> TooSmallFollower(route.points.last())
            route.kind == RouteKind.TRACK -> TrackFollower(route)
            else -> PointsFollower(route.points)
        }
    }
}

/** [GpxRouteReader] refuses such a route. If one gets here, it only says where it is: it cannot tell when it ends. */
private class TooSmallFollower(private val place: RoutePoint) : RouteFollower {
    override fun onFix(fix: Fix) = guidanceTo(RouteStatus.APPROACHING, fix.position, place.position, place.name)
}

internal fun guidanceTo(status: RouteStatus, from: LatLon, to: LatLon, name: String? = null, toEnd: Boolean = false) =
    RouteGuidance(status, GeoMath.haversineMeters(from, to), GeoMath.bearingDegrees(from, to), name, toEnd)
