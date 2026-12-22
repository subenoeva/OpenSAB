package com.opensab.domain.maintenance

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentMileage
import kotlinx.serialization.Serializable

/**
 * The distance one motorcycle has covered since [sinceMillis], segment by segment. The ride log can
 * be edited; the road ridden cannot. So a segment is credited once, to the motorcycle that recorded
 * it, and nothing done to the log afterwards takes it away: deleting, expiring, joining or splitting
 * rides, also with those of another bike.
 */
@Serializable
data class OdometerLedger(
    /** Segments that ended before this are already in the reading the count started from. */
    val sinceMillis: Long = 0,
    val segments: Map<String, Double> = emptyMap(),
    /** What the segment being recorded at [sinceMillis] had covered by then. */
    val alreadyCounted: Map<String, Double> = emptyMap(),
) {
    val totalMeters: Double get() = segments.values.sum()

    /**
     * Credits what [log], every ride on the phone, and [pending], segments whose ride may be gone,
     * hold for [address]. Idempotent; never lowers.
     */
    fun reconcile(address: String, log: List<RideDocument>, pending: List<SegmentMileage> = emptyList()): OdometerLedger {
        val credited = segments.toMutableMap()
        for (segment in log.flatMap { it.mileageBySegment() } + pending) {
            val end = segment.endMillis ?: continue
            if (!segment.vehicleAddress.equals(address, ignoreCase = true)) continue
            // An imported or restored ride from before the count started was not ridden since.
            if (segment.segmentId !in segments && end < sinceMillis) continue
            val meters = segment.meters - (alreadyCounted[segment.segmentId] ?: 0.0)
            if (!meters.isFinite() || meters <= 0) continue
            credited[segment.segmentId] = maxOf(meters, credited[segment.segmentId] ?: 0.0)
        }
        return copy(segments = credited)
    }

    companion object {
        /** An empty count from [nowMillis]; [live] is the ride being recorded, whose past does not count. */
        fun from(nowMillis: Long, live: LiveRide?): OdometerLedger =
            OdometerLedger(nowMillis, alreadyCounted = live?.let { mapOf(it.segmentId to it.distanceMeters) }.orEmpty())
    }
}
