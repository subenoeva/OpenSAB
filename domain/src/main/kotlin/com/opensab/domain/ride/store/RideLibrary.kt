package com.opensab.domain.ride.store

import com.opensab.domain.ride.RideCommandSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the screens see of the ride store: the closed rides, a ride's tracks, and the edit queue. */
interface RideLibrary : RideCommandSink {
    /** Closed rides, newest first. */
    val rides: StateFlow<List<RideDocument>>

    /**
     * Closed segments whose distance nobody has taken yet. On disk before the ride can be touched, so
     * it outlives any edit of the log and the process, until [RideCommand.MileageTaken].
     */
    val pendingMileage: StateFlow<List<SegmentMileage>> get() = NO_MILEAGE

    /** Each time a segment closes with fixes, its ride as it now stands. */
    val saved: SharedFlow<RideDocument>

    suspend fun load(rideId: String): LoadedRide?

    /** Waits until every command submitted so far has been applied. */
    suspend fun flush()

    private companion object {
        val NO_MILEAGE = MutableStateFlow(emptyList<SegmentMileage>())
    }
}
