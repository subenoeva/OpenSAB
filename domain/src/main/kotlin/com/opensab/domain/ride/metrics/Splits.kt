package com.opensab.domain.ride.metrics

import com.opensab.domain.ride.Fix
import kotlinx.serialization.Serializable

@Serializable
data class Split(
    val index: Int,
    val distanceMeters: Double,
    val durationMillis: Long,
    /** Null unless every fix of the ride carries an altitude. */
    val elevationDeltaMeters: Double? = null,
    /** The moment the split's last metre was ridden: a stop that started before it is in it or an earlier one. */
    val endMillis: Long = 0,
)

/** Per-kilometre table: time and climb for each full kilometre, plus the remainder. Ignition-off time is in none. */
object Splits {

    const val SPLIT_METERS = 1_000.0
    private const val MIN_PARTIAL_METERS = 0.5

    fun of(segments: List<List<Fix>>): List<Split> {
        val fixes = segments.flatten()
        if (fixes.size < 2) return emptyList()
        val withAltitude = fixes.all { it.altitudeMeters != null }
        val splits = mutableListOf<Split>()
        var distance = 0.0
        var millis = 0.0
        var startAltitude = fixes.first().altitudeMeters

        fun emit(meters: Double, endAltitude: Double?, endMillis: Long) {
            val delta = if (withAltitude && endAltitude != null && startAltitude != null) endAltitude - startAltitude!! else null
            splits += Split(splits.size + 1, meters, Math.round(millis), delta, endMillis)
            startAltitude = endAltitude
            distance = 0.0
            millis = 0.0
        }

        for (segment in segments) {
            val _ = segment.zipWithNext { a, b ->
                val legMeters = Distance.legMeters(a, b)
                val legMillis = (b.timeMillis - a.timeMillis).toDouble()
                if (legMeters <= 0.0) {
                    millis += legMillis
                    return@zipWithNext
                }
                var walked = 0.0
                while (distance + (legMeters - walked) >= SPLIT_METERS) {
                    val need = SPLIT_METERS - distance
                    walked += need
                    millis += legMillis * need / legMeters
                    emit(SPLIT_METERS, interpolate(a, b, walked / legMeters), a.timeMillis + Math.round(legMillis * walked / legMeters))
                }
                distance += legMeters - walked
                millis += legMillis * (legMeters - walked) / legMeters
            }
        }
        if (distance >= MIN_PARTIAL_METERS) emit(distance, fixes.last().altitudeMeters, fixes.last().timeMillis)
        return splits
    }

    private fun interpolate(a: Fix, b: Fix, fraction: Double): Double? {
        val from = a.altitudeMeters ?: return null
        val to = b.altitudeMeters ?: return null
        return from + (to - from) * fraction
    }
}
