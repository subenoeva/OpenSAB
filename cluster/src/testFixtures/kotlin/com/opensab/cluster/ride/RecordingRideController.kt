package com.opensab.cluster.ride

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.RideController
import com.opensab.domain.ride.RideHalt
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * [RideController] double that records every order. The test moves [live] and [halted], except that an
 * accepted [startNew] leaves the stopped ride behind at once, as the page counts on.
 *
 * Owner: the test that constructs it.
 */
class RecordingRideController(live: LiveRide? = null, halted: RideHalt? = null) : RideController {

    override val live = MutableStateFlow(live)
    override val halted = MutableStateFlow(halted)

    val calls = mutableListOf<String>()

    var accepts = true
    var startsAs: String? = "new"

    /** What resuming does to the ride, for a test where it closes it. */
    var onResume: () -> Unit = {}

    override fun pause(): Boolean = accepts.also { calls += "pause" }

    override fun resume(): Boolean = accepts.also {
        calls += "resume"
        onResume()
    }

    override fun markSpot(): Boolean = accepts.also { calls += "markSpot" }

    override fun endAndSave(): Boolean = accepts.also { calls += "endAndSave" }

    override fun startNew(): String? = startsAs.also {
        calls += "startNew"
        if (it != null) halted.value = null
    }
}
