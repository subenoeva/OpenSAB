package com.opensab.sab.session.vehicle

/**
 * A cluster whose rendering has been checked on the motorcycle, down to the firmware version.
 *
 * An accepted frame is not a painted one: the link acknowledges characters and icons the panel
 * never shows, so none of this can be learnt at run time. A cluster that is not listed here,
 * or that is listed with another firmware, keeps being driven exactly as if nothing were known.
 *
 * [com.opensab.sab.session.projection.MeasuredGlyphs] holds the character set. It is shared by the
 * whole list for as long as the list has one entry.
 */
enum class MeasuredCluster(
    private val seriesCode: String,
    private val firmware: String,
    /** Icons the popup slot paints. It acknowledges the others and leaves a hole beside the text. */
    val popUpIconIds: IntRange
) {
    SERIES_0536_FW_10_01(
        seriesCode = "0536",
        firmware = "10.01",
        popUpIconIds = 18..85
    );

    companion object {
        /** The rider's word wins: a cluster declared as [ClusterDisplay.SEGMENT] is not the one measured. */
        fun of(vehicle: KnownVehicle): MeasuredCluster? =
            if (vehicle.clusterDisplay != ClusterDisplay.COLOR) null
            else entries.firstOrNull {
                it.seriesCode == vehicle.vehicleInfo.seriesCode &&
                    it.firmware == vehicle.firmwareVersion?.versionString
            }
    }
}
