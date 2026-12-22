package com.opensab.domain.ride

import com.opensab.domain.ride.metrics.AltitudeSource
import com.opensab.domain.ride.metrics.CurveStats
import com.opensab.domain.ride.metrics.ElevationStats
import com.opensab.domain.ride.metrics.Split
import com.opensab.domain.ride.metrics.Stop
import kotlinx.serialization.Serializable

/**
 * Everything the log shows about a ride, derived from its segments and recomputable from them: a
 * summary whose [summaryVersion] is older than [RideSummarizer.VERSION] is rebuilt from the track.
 */
@Serializable
data class RideSummary(
    val summaryVersion: Int,
    val startMillis: Long,
    val endMillis: Long,
    val distanceMeters: Double,
    val durationMillis: Long,
    val movingMillis: Long,
    val averageMovingSpeedMps: Double? = null,
    val averageSpeedMps: Double? = null,
    val maxSpeedMps: Double? = null,
    val elevation: ElevationStats = ElevationStats(AltitudeSource.NONE),
    val stops: List<Stop> = emptyList(),
    val curves: CurveStats = CurveStats(0, 0, 0.0),
    val maxLeanRightDegrees: Double? = null,
    val maxLeanLeftDegrees: Double? = null,
    val splits: List<Split> = emptyList(),
    /** Encoded polyline of at most [RoutePreview.MAX_POINTS] points. */
    val preview: String = "",
    val weather: RideWeather? = null,
) {
    override fun toString(): String =
        "RideSummary(startMillis=$startMillis, distanceMeters=$distanceMeters, stops=${stops.size})"
}
