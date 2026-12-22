package com.opensab.domain.ride.store

import com.opensab.domain.ride.RideCommandSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the store would not do rather than lose something: every ride is still there. */
enum class RideRefusal {
    /** A ride was not deleted, whether the rider asked for it or it had expired. */
    DELETE,

    /** Rides were not joined, or a segment was not split off. */
    REARRANGE,
}

/** What the screens see of the ride store: the closed rides, a ride's tracks, and the edit queue. */
interface RideLibrary : RideCommandSink {
    /** Closed rides, newest first. */
    val rides: StateFlow<List<RideDocument>>

    /**
     * Closed segments whose distance nobody has taken yet. On disk before the ride can be touched, so
     * it outlives any edit of the log and the process, until [RideCommand.MileageTaken].
     */
    val pendingMileage: StateFlow<List<SegmentMileage>> get() = NO_MILEAGE

    /** What was refused and the rider has not been told yet. */
    val refused: StateFlow<Set<RideRefusal>> get() = NOTHING_REFUSED

    /** The rider has been told of [told]. */
    fun refusalsShown(told: Set<RideRefusal>) = Unit

    /** Each time a segment closes with fixes, its ride as it now stands. */
    val saved: SharedFlow<RideDocument>

    /**
     * Rides of an import that took effect, but whose place in the log is taken by something else.
     * They are kept aside and tried again at every start.
     */
    val waiting: StateFlow<Int> get() = NONE_WAITING

    suspend fun load(rideId: String): LoadedRide?

    /** Waits until every command submitted so far has been applied. */
    suspend fun flush()

    private companion object {
        val NO_MILEAGE = MutableStateFlow(emptyList<SegmentMileage>())
        val NONE_WAITING = MutableStateFlow(0)
        val NOTHING_REFUSED = MutableStateFlow(emptySet<RideRefusal>())
    }
}
