package com.opensab.app.ui.rides

import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit

/** The ride at the top of the log, told as the log tells it. */
data class LastRide(val ride: RideDocument, val unit: RideDistanceUnit, val showVehicle: Boolean = false)

object LastRidePresentation {

    fun of(rides: List<RideDocument>, unit: RideDistanceUnit): LastRide? =
        rides.filter { it.summary != null }
            // By when it was ridden, not by when it got here: the first of two that started together, as in the log.
            .maxByOrNull { it.summary!!.startMillis }
            ?.let { LastRide(it, unit, showVehicle = RidesPresentation.vehicles(rides).size > 1) }
}
