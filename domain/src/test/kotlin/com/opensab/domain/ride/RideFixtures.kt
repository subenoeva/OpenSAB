package com.opensab.domain.ride

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.metrics.GapBefore
import com.opensab.domain.ride.metrics.TrackPiece

/** 2026-06-14T09:30:00Z, the instant of the golden track record. */
internal const val T0 = 1_781_429_400_000L

internal fun fixAt(
    seconds: Long,
    position: LatLon,
    accuracy: Double? = 5.0,
    speed: Double? = null,
    bearing: Double? = null,
    altitude: Double? = null,
    pressure: Double? = null,
    msl: Boolean = true,
    verticalAccuracy: Double? = null,
): Fix = Fix(
    timeMillis = T0 + seconds * 1_000,
    latitude = position.latitude,
    longitude = position.longitude,
    altitudeMeters = altitude,
    altitudeIsMsl = altitude != null && msl,
    speedMps = speed,
    bearingDegrees = bearing,
    horizontalAccuracyMeters = accuracy,
    verticalAccuracyMeters = verticalAccuracy,
    pressureHpa = pressure,
)

/** The reference ride of the spec: four corners one minute apart. */
internal val referenceRide: List<Fix> = listOf(
    fixAt(0, LatLon(42.5, -8.8)),
    fixAt(60, LatLon(42.5, -8.79)),
    fixAt(120, LatLon(42.509, -8.79)),
    fixAt(180, LatLon(42.509, -8.8)),
)

/** 1 km at 10 m/s, 5 km and [climb] metres with the ride paused, and another kilometre. */
internal fun pausedRide(climb: Double = 200.0): List<TrackPiece> {
    val origin = LatLon(42.5, -8.8)
    fun kilometre(fromSecond: Long, from: LatLon, altitude: Double) =
        (0..100).map { fixAt(fromSecond + it, east(from, it * 10.0), speed = 10.0, bearing = 90.0, altitude = altitude) }
    return listOf(
        TrackPiece(kilometre(0, origin, altitude = 100.0), GapBefore.NONE),
        TrackPiece(kilometre(700, east(origin, 6_000.0), altitude = 100.0 + climb), GapBefore.PAUSE),
    )
}

/** What a test resource next to the ride tests holds. */
internal fun rideResource(name: String): String =
    checkNotNull(RideSummary::class.java.getResource("/com/opensab/domain/ride/$name")) { name }.readText()

internal fun east(origin: LatLon, meters: Double): LatLon =
    GeoMath.offsetMeters(origin, northMeters = 0.0, eastMeters = meters)
