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
) {
    val mergeWindowMillis: Long get() = mergeWindowMinutes.coerceIn(0, 60) * 60_000L
}
