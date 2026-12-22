package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon

data class RoutePoint(val position: LatLon, val name: String? = null) {
    override fun toString(): String = "RoutePoint(redacted)"
}

enum class RouteKind {
    /** A dense line that follows the road: the rider can be on it, off it or riding it backwards. */
    TRACK,

    /** Points to visit in order. The road between them is unknown, so leaving it means nothing. */
    POINTS,
}

/**
 * What a `.gpx` file asks to follow.
 *
 * @param points the line of a [RouteKind.TRACK], or the points to visit of a [RouteKind.POINTS].
 * @param waypoints the named places of the file, only for a [RouteKind.TRACK].
 */
data class GpxRoute(
    val name: String?,
    val kind: RouteKind,
    val points: List<RoutePoint>,
    val waypoints: List<RoutePoint> = emptyList(),
) {
    override fun toString(): String = "GpxRoute(kind=$kind, points=${points.size}, waypoints=${waypoints.size})"
}

/** What a phone's GPS tells apart while riding: points closer than this need a bend between them to be worth showing. */
internal const val RESOLUTION_METERS = 40.0

/** A bend that strays less than this from straight, or is closer than this to another, is lost in the error of the GPS. */
internal const val BEND_METERS = 10.0

/** How near a point the guidance turns to the next one, at the least. */
internal const val PASSED_METERS = 15.0

/** How far from its start a route has to go. In less, the error of the GPS is too much of it to tell where the rider is. */
internal const val MIN_EXTENT_METERS = 100.0

/** The route never gets [MIN_EXTENT_METERS] away from its first point. One single place is fine. */
internal fun GpxRoute.isTooSmall(): Boolean {
    val first = points.first().position
    return points.any { it.position != first } && points.none { GeoMath.haversineMeters(first, it.position) >= MIN_EXTENT_METERS }
}
