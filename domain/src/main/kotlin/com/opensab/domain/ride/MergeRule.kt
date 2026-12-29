package com.opensab.domain.ride

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import kotlin.math.abs

/** The last closed segment on the phone, which a new one may continue. */
data class PreviousSegment(
    val rideId: String,
    val vehicleAddress: String?,
    val endMillis: Long,
    val endPosition: LatLon?,
    val endedByRider: Boolean = false,
)

/**
 * Whether a new segment continues the previous ride. A fuel stop or a dropped link does not split a
 * ride in two. In this order:
 *
 * 1. With no previous segment, or no merge window, it is a new ride.
 * 2. So it is if the rider ended the previous one, or it ended by the barrier: see `MergeBarrier`.
 * 3. So it is on another motorcycle.
 * 4. So it is further than the merge window from the end of the previous one, either way: a clock set
 *    back a little still joins, a long step back does not.
 * 5. So it is if the first fix is over [MAX_DISTANCE_METERS] from where the previous one ended.
 * 6. Otherwise it continues it. With no fix yet, or no end position, time alone decides.
 */
object MergeRule {

    const val MAX_DISTANCE_METERS = 1_000.0

    fun joins(
        previous: PreviousSegment?,
        vehicleAddress: String?,
        startMillis: Long,
        mergeWindowMillis: Long,
        firstFix: LatLon?,
        barrierMillis: Long? = null,
    ): Boolean {
        if (previous == null || mergeWindowMillis <= 0) return false
        if (previous.endedByRider || barrierMillis != null && previous.endMillis <= barrierMillis) return false
        if (previous.vehicleAddress != vehicleAddress) return false
        if (abs(startMillis - previous.endMillis) > mergeWindowMillis) return false
        val end = previous.endPosition
        if (firstFix != null && end != null && GeoMath.haversineMeters(end, firstFix) > MAX_DISTANCE_METERS) return false
        return true
    }
}
