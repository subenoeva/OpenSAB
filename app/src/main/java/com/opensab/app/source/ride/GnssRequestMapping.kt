package com.opensab.app.source.ride

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.GnssRequest

/** What a platform location request needs, in plain types so the translation is tested on the JVM. */
data class PlatformLocationRequest(
    val intervalMillis: Long,
    val minUpdateDistanceMeters: Float,
    val maxUpdateDelayMillis: Long,
)

/** The fields of a platform `Location`, null where the platform reported nothing. */
data class LocationFields(
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    /** Above the WGS84 ellipsoid. */
    val altitude: Double?,
    /** Above mean sea level, Android 14 and later. */
    val mslAltitude: Double?,
    val speed: Float?,
    val bearing: Float?,
    val accuracy: Float?,
    val verticalAccuracy: Float?,
    val satellites: Int?,
) {
    override fun toString(): String = "LocationFields(timeMillis=$timeMillis, accuracy=$accuracy)"
}

object GnssRequestMapping {

    fun platformRequest(request: GnssRequest): PlatformLocationRequest = PlatformLocationRequest(
        intervalMillis = request.intervalMillis,
        minUpdateDistanceMeters = request.minDistanceMeters.toFloat(),
        maxUpdateDelayMillis = request.maxUpdateDelayMillis,
    )

    /** The sea-level altitude when the platform has one; the ellipsoid one, marked as such, otherwise. */
    fun fixOf(location: LocationFields): Fix = Fix(
        timeMillis = location.timeMillis,
        latitude = location.latitude,
        longitude = location.longitude,
        altitudeMeters = location.mslAltitude ?: location.altitude,
        altitudeIsMsl = location.mslAltitude != null,
        speedMps = location.speed?.toDouble(),
        bearingDegrees = location.bearing?.toDouble(),
        horizontalAccuracyMeters = location.accuracy?.toDouble(),
        verticalAccuracyMeters = location.verticalAccuracy?.toDouble(),
        satellites = location.satellites,
    )
}
