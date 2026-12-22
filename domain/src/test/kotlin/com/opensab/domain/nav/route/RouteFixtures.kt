package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

/** Metres north and east of an invented origin, so a test reads like a map. */
internal data class M(val north: Double, val east: Double) {
    constructor(north: Int, east: Int) : this(north.toDouble(), east.toDouble())

    val position: LatLon get() = GeoMath.offsetMeters(LatLon(40.0, -3.0), north, east)
}

/** The straight stretches between [corners], with a point every [step] metres. */
internal fun dense(vararg corners: M, step: Double = 20.0): List<M> = buildList {
    add(corners.first())
    corners.toList().zipWithNext { a, b ->
        val length = kotlin.math.hypot(b.north - a.north, b.east - a.east)
        val pieces = kotlin.math.ceil(length / step).toInt()
        for (i in 1..pieces) add(M(a.north + (b.north - a.north) * i / pieces, a.east + (b.east - a.east) * i / pieces))
    }
}

internal fun track(line: List<M>, vararg waypoints: Pair<M, String>) = GpxRoute(
    name = "Test",
    kind = RouteKind.TRACK,
    points = line.map { RoutePoint(it.position) },
    waypoints = waypoints.map { (at, name) -> RoutePoint(at.position, name) },
)

/** A rider with a receiver: one fix a second at 20 m/s, with the course it would report. */
internal class Rider(private val follower: RouteFollower, private val withCourse: Boolean = true) {
    private var time = 1_000_000L
    private var at: M? = null

    /** Every guidance given along the way, so a test can look for what must never have been said. */
    val seen = mutableListOf<RouteGuidance>()

    fun ride(vararg corners: M): RouteGuidance {
        for (place in dense(*corners)) fix(place)
        return seen.last()
    }

    /** Stands where it is for as long as it takes to believe it has arrived. */
    fun stop(): RouteGuidance {
        val here = at!!
        repeat(3) { fix(here) }
        return seen.last()
    }

    fun gap(seconds: Int) = apply { time += seconds * 1_000L }

    /** @param heading the course the receiver measures, by Doppler and not from places that carry noise. */
    fun fix(place: M, heading: Double? = null): RouteGuidance {
        val from = at
        val moved = from != null && from != place
        time += 1_000
        at = place
        return follower.onFix(
            Fix(
                timeMillis = time,
                latitude = place.position.latitude,
                longitude = place.position.longitude,
                speedMps = if (withCourse) (if (moved) 20.0 else 0.0) else null,
                bearingDegrees = if (withCourse && moved) heading ?: GeoMath.bearingDegrees(from.position, place.position) else null,
                horizontalAccuracyMeters = 5.0,
            )
        ).also { seen += it }
    }
}
