package com.opensab.domain.ride.store

import com.opensab.domain.ride.RideCommandSink
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the screens see of the ride store: the closed rides, a ride's tracks, and the edit queue. */
interface RideLibrary : RideCommandSink {
    /** Closed rides, newest first. */
    val rides: StateFlow<List<RideDocument>>

    /** Each time a segment closes with fixes, its ride as it now stands. */
    val saved: SharedFlow<RideDocument>

    /**
     * Rides of an import that took effect, but whose place in the log is taken by something else.
     * They are kept aside and tried again at every start.
     */
    val waiting: StateFlow<Int>

    suspend fun load(rideId: String): LoadedRide?

    /** Waits until every command submitted so far has been applied. */
    suspend fun flush()
}
