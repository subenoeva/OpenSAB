package com.opensab.sab.protocol.assignment

import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.protocol.vehicle.VehicleType

/**
 * Whether the assignment has to register the colours. A cluster known to have no palette skips them;
 * anything unknown registers them, because a palette left out cannot be told from the phone. The pages
 * carry the same colour ids either way.
 */
object ColorRegistrationPolicy {

    private val WITHOUT_PALETTE =
        setOf("03F5", "0365", "03BC", "0401", "0434", "0448", "04B6", "03B5", "04B5", "052B")

    fun isNeeded(info: VehicleInformation): Boolean =
        info.vehicleType != VehicleType.AUTOMOTIVE && info.seriesCode.uppercase() !in WITHOUT_PALETTE
}
