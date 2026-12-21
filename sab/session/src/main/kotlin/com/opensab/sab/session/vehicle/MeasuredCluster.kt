package com.opensab.sab.session.vehicle

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * A cluster whose rendering has been checked on the motorcycle, down to the firmware version.
 *
 * An accepted frame is not a painted one: the link acknowledges characters, icons and repaints the
 * panel never shows, so none of this can be learnt at run time. A cluster that is not listed here,
 * or that is listed with another firmware, keeps being driven exactly as if nothing were known.
 *
 * [com.opensab.sab.session.projection.MeasuredGlyphs] holds the character set. It is shared by the
 * whole list for as long as the list has one entry.
 */
enum class MeasuredCluster(
    private val seriesCode: String,
    private val firmware: String,
    /** Icons the popup slot paints. It acknowledges the others and leaves a hole beside the text. */
    val popUpIconIds: IntRange,
    /**
     * Shortest gap between two repaints of the centre area. The panel samples it about five times
     * a second and drops what falls in between, so writing faster only spends the link.
     */
    val refreshInterval: Duration
) {
    SERIES_0536_FW_10_01(
        seriesCode = "0536",
        firmware = "10.01",
        popUpIconIds = 18..85,
        refreshInterval = 300.milliseconds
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
