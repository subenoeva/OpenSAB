package com.opensab.app.ui.rides

import com.opensab.app.ui.rides.map.SceneBounds
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.export.PrivacyTrimmer
import com.opensab.domain.ride.metrics.Elevation
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.settings.PrivateZone
import kotlin.math.roundToInt

/**
 * Privacy-filtered geometry for the shareable ride postcard: segments already passed through
 * [PrivacyTrimmer], their bounding box, and a normalized `[0, 1]` elevation silhouette.
 */
data class RidePostcardData(
    val segments: List<List<LatLon>>,
    val bounds: SceneBounds?,
    val elevation: List<Float>,
)

object RidePostcardBuilder {

    private const val SILHOUETTE_POINTS = 72

    fun build(segments: List<RecordedTrack>, trimMeters: Int, zones: List<PrivateZone>): RidePostcardData {
        val trimmed = PrivacyTrimmer.trim(segments, trimMeters, zones)
        val lines = trimmed.segments.filter { it.size >= 2 }.map { seg -> seg.map { it.position } }
        val allPoints = lines.flatten()
        val bounds = if (allPoints.isEmpty()) {
            null
        } else {
            SceneBounds(
                minLatitude = allPoints.minOf { it.latitude },
                maxLatitude = allPoints.maxOf { it.latitude },
                minLongitude = allPoints.minOf { it.longitude },
                maxLongitude = allPoints.maxOf { it.longitude },
            )
        }
        val rawElevation = Elevation.series(trimmed.pieces).second.map { it.second }
        val silhouette = normalizeSilhouette(rawElevation)
        return RidePostcardData(lines, bounds, silhouette)
    }

    private fun normalizeSilhouette(values: List<Double>): List<Float> {
        if (values.size < 2) return emptyList()
        val sampled = if (values.size <= SILHOUETTE_POINTS) {
            values
        } else {
            (0 until SILHOUETTE_POINTS).map { i ->
                val idx = (i.toDouble() / (SILHOUETTE_POINTS - 1) * (values.lastIndex)).toInt().coerceIn(0, values.lastIndex)
                values[idx]
            }
        }
        val min = sampled.min()
        val max = sampled.max()
        val span = (max - min).takeIf { it > 0.5 } ?: return List(sampled.size) { 0.5f }
        return sampled.map { ((it - min) / span).toFloat().coerceIn(0f, 1f) }
    }
}

/** How big a gallery photo is decoded for the postcard's background: never more than the card needs. */
object PostcardPhoto {

    const val MAX_SIDE = 1440

    data class Size(val width: Int, val height: Int)

    /** [width] x [height] shrunk so its long side is at most [maxSide], keeping its shape. */
    fun scaled(width: Int, height: Int, maxSide: Int = MAX_SIDE): Size {
        val longSide = maxOf(width, height)
        if (longSide <= maxSide) return Size(width, height)
        val ratio = maxSide.toDouble() / longSide
        return Size((width * ratio).roundToInt().coerceAtLeast(1), (height * ratio).roundToInt().coerceAtLeast(1))
    }

    /** The power-of-two sample size that brings the long side under [maxSide]; 1 for an unknown size. */
    fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE): Int {
        val longSide = maxOf(width, height)
        var sample = 1
        while (longSide / sample > maxSide) sample *= 2
        return sample
    }
}
