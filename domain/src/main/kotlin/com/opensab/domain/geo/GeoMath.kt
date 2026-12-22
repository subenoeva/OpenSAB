package com.opensab.domain.geo

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on the WGS84 sphere, in decimal degrees. */
data class LatLon(val latitude: Double, val longitude: Double) {
    override fun toString(): String = "LatLon(redacted)"
}

/** Great-circle geometry on a sphere of [EARTH_RADIUS_METERS], shared by the weather and the ride log. */
object GeoMath {

    const val EARTH_RADIUS_METERS = 6_371_000.0

    fun haversineMeters(a: LatLon, b: LatLon): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) *
            sin(dLon / 2) * sin(dLon / 2)
        return EARTH_RADIUS_METERS * 2 * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Initial bearing from [from] to [to], clockwise from north, in `[0, 360)`. */
    fun bearingDegrees(from: LatLon, to: LatLon): Double {
        val phi1 = Math.toRadians(from.latitude)
        val phi2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return normalize(Math.toDegrees(atan2(y, x)))
    }

    /** The shortest signed turn from [fromDegrees] to [toDegrees], in `(-180, 180]`; positive is clockwise. */
    fun angularDelta(fromDegrees: Double, toDegrees: Double): Double {
        val delta = normalize(toDegrees - fromDegrees)
        return if (delta > 180.0) delta - 360.0 else delta
    }

    /** The point [northMeters] and [eastMeters] away from [origin] along one great circle. */
    fun offsetMeters(origin: LatLon, northMeters: Double, eastMeters: Double): LatLon {
        val distance = hypot(northMeters, eastMeters) / EARTH_RADIUS_METERS
        val bearing = atan2(eastMeters, northMeters)
        val phi1 = Math.toRadians(origin.latitude)
        val lambda1 = Math.toRadians(origin.longitude)
        val phi2 = asin(sin(phi1) * cos(distance) + cos(phi1) * sin(distance) * cos(bearing))
        val lambda2 = lambda1 + atan2(
            sin(bearing) * sin(distance) * cos(phi1),
            cos(distance) - sin(phi1) * sin(phi2)
        )
        return LatLon(Math.toDegrees(phi2), Math.toDegrees(lambda2))
    }

    private fun normalize(degrees: Double): Double = ((degrees % 360.0) + 360.0) % 360.0
}
