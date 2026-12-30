package com.opensab.sab.protocol.vehicle

/** What [VehicleInformation.vehicleType] can say. */
object VehicleType {
    const val AUTOMOTIVE = 0
    const val MOTORCYCLE = 1

    /** The vehicle did not say. It is not 0, which would make it a car. */
    const val UNKNOWN = 0xFF
}
