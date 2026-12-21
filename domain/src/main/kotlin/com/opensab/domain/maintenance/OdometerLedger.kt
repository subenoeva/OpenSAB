package com.opensab.domain.maintenance

import com.opensab.domain.ride.store.RideDocument
import kotlinx.serialization.Serializable

/** A ride of the log as last seen: enough to tell a deleted ride from one joined or split. */
@Serializable
data class CountedRide(val id: String, val segmentIds: List<String>, val meters: Double)

/** Distance ridden in segments that are no longer in the log. */
@Serializable
data class RemovedDistance(val segmentIds: List<String>, val meters: Double)

/**
 * The distance one motorcycle has covered with OpenSAB. The ride log can be edited; the road ridden
 * cannot, so a deleted or expired ride keeps counting. Joining and splitting rides only moves
 * segments around: a ride counts as gone only when its segments are nowhere in the log.
 */
@Serializable
data class OdometerLedger(
    val rides: List<CountedRide> = emptyList(),
    val removed: List<RemovedDistance> = emptyList(),
) {
    val totalMeters: Double get() = rides.sumOf { it.meters } + removed.sumOf { it.meters }

    /**
     * Brings the ledger up to date with [log], every ride on the phone. Idempotent, and safe to call
     * after any number of edits. A ride joined into one of another bike counts for that bike.
     */
    fun reconcile(address: String, log: List<RideDocument>): OdometerLedger {
        val before = rides.associateBy { it.id }
        val current = log.map { ride ->
            val meters = ride.summary?.distanceMeters?.takeIf { it.isFinite() && it > 0 } ?: 0.0
            // A track this version cannot read has no distance of its own: the last one known stands.
            val known = if (ride.unsupported) before[ride.id]?.meters ?: 0.0 else 0.0
            CountedRide(ride.id, ride.segmentIds.ifEmpty { listOf("ride:${ride.id}") }, maxOf(meters, known))
        }
        val mine = log.zip(current).filter { (ride, _) -> ride.vehicleAddress.equals(address, ignoreCase = true) }.map { it.second }
        val currentBySegment = current.flatMap { ride -> ride.segmentIds.map { it to ride } }.toMap()

        // A distance whose segments are back was never gone: the ride counts by itself again.
        val stillRemoved = removed.filter { gone -> gone.segmentIds.none(currentBySegment::containsKey) }
        return OdometerLedger(mine, stillRemoved + newlyRemoved(currentBySegment))
    }

    private fun newlyRemoved(currentBySegment: Map<String, CountedRide>): List<RemovedDistance> {
        val beforeBySegment = rides.flatMap { ride -> ride.segmentIds.map { it to ride } }.toMap()
        val seen = mutableSetOf<String>()
        val result = mutableListOf<RemovedDistance>()
        for (start in rides) {
            if (start.segmentIds.all(seen::contains)) continue
            // Every ride, old or new, reachable through shared segments: what an edit moved around.
            val old = mutableMapOf<String, CountedRide>()
            val new = mutableMapOf<String, CountedRide>()
            val queue = ArrayDeque(start.segmentIds)
            while (queue.isNotEmpty()) {
                val segment = queue.removeFirst()
                if (!seen.add(segment)) continue
                beforeBySegment[segment]?.let { if (old.put(it.id, it) == null) queue += it.segmentIds }
                currentBySegment[segment]?.let { if (new.put(it.id, it) == null) queue += it.segmentIds }
            }
            val missing = old.values.flatMap { it.segmentIds }.filterNot(currentBySegment::containsKey)
            val lost = old.values.sumOf { it.meters } - new.values.sumOf { it.meters }
            if (missing.isNotEmpty() && lost > 0) result += RemovedDistance(missing, lost)
        }
        return result
    }
}
