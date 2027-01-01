package com.opensab.domain.settings

import com.opensab.domain.ride.RideGnssMode
import com.opensab.domain.ride.store.RideRetention
import kotlinx.serialization.Serializable

/** A circle whose fixes are recorded but never exported. */
@Serializable
data class PrivateZone(val latitude: Double, val longitude: Double, val radiusMeters: Int) {
    override fun toString(): String = "PrivateZone(radiusMeters=$radiusMeters)"
}

enum class RideDistanceUnit { KILOMETERS, MILES }

/** What a ride's map shows under the route when the street map is on. */
enum class RideMapLayer { STREETS, SATELLITE }

private const val METERS_PER_MILE = 1_609.344

/**
 * The least a ride has to measure to stay in the log. Round figures in the rider's own unit, so the
 * limit is always the one on screen.
 */
enum class RideMinimumDistance(private val kilometres: Int, private val miles: Int) {
    OFF(0, 0), SHORT(5, 3), MEDIUM(10, 6), LONG(20, 12);

    fun inUnit(unit: RideDistanceUnit): Int = if (unit == RideDistanceUnit.MILES) miles else kilometres

    fun meters(unit: RideDistanceUnit): Double =
        inUnit(unit) * if (unit == RideDistanceUnit.MILES) METERS_PER_MILE else 1_000.0
}

/** The ride log. On by default, kept forever, exported whole unless the rider says otherwise. */
@Serializable
data class RideSettings(
    val enabled: Boolean = true,
    val gnssMode: RideGnssMode = RideGnssMode.BALANCED,
    val mergeWindowMinutes: Int = 15,
    val retention: RideRetention = RideRetention.FOREVER,
    val exportTrimMeters: Int = 0,
    val privateZones: List<PrivateZone> = emptyList(),
    val distanceUnit: RideDistanceUnit = RideDistanceUnit.KILOMETERS,
    val notifyOnSave: Boolean = true,
    /** A ride's map over streets, fetched from the map provider only while the rider looks at it. */
    val streetMap: Boolean = true,
    /** Streets or satellite, picked from the layers button on a ride's map. */
    val mapLayer: RideMapLayer = RideMapLayer.STREETS,
    /** Rides recorded by themselves that end shorter are not kept. Off unless the rider asks. */
    val minimumDistance: RideMinimumDistance = RideMinimumDistance.OFF,
) {
    /** 0 when every ride is kept. */
    val minimumMeters: Double get() = minimumDistance.meters(distanceUnit)
    val mergeWindowMillis: Long get() = mergeWindowMinutes.coerceIn(0, 60) * 60_000L
}
