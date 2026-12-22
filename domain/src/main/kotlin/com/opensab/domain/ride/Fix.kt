package com.opensab.domain.ride

import com.opensab.domain.geo.LatLon

/**
 * One position fix as the receiver measured it, already past [FixFilter]. Every optional field is
 * null when the receiver did not report it: an absent value is never written as zero.
 */
data class Fix(
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    /** True when [altitudeMeters] is above mean sea level; false means above the WGS84 ellipsoid. */
    val altitudeIsMsl: Boolean = false,
    /** Doppler speed from the receiver, not derived from positions. */
    val speedMps: Double? = null,
    val bearingDegrees: Double? = null,
    val horizontalAccuracyMeters: Double? = null,
    val verticalAccuracyMeters: Double? = null,
    val satellites: Int? = null,
    val pressureHpa: Double? = null,
) {
    override fun toString(): String =
        "Fix(timeMillis=$timeMillis, accuracy=$horizontalAccuracyMeters, satellites=$satellites)"

    val position: LatLon get() = LatLon(latitude, longitude)
}
