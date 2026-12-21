package com.opensab.domain.nav.route

import com.opensab.domain.geo.LatLon

data class RoutePoint(val position: LatLon, val name: String? = null)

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
)
