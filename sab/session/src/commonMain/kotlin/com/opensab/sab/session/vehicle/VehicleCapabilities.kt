package com.opensab.sab.session.vehicle

import com.opensab.logging.DeviceAlias
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.opensab.logging.Log
import com.opensab.sab.protocol.vehicle.SwitchType
import kotlin.concurrent.Volatile

/**
 * Derived from the rider-declared [ClusterDisplay] together with the raw Display Capability byte
 * array read over GATT during the identity step.
 */
data class VehicleCapabilities(
    val segmentDisplay: Boolean = false,
    val declaredCapabilities: Set<Int> = emptySet(),
    /**
     * The handlebar is known to be a four-way pad where right is SELECT, a short left is BACK and a
     * held left is MENU. False for every layout nobody has checked on a motorcycle.
     */
    val fourWayPad: Boolean = false,
    /** What the panel is known to paint, or null to treat it as any other: see [MeasuredCluster]. */
    val measured: MeasuredCluster? = null,
    val quirks: ClusterQuirks = ClusterQuirks()
) {

    /** A segment cluster has no palette to address. */
    val supportsColor: Boolean get() = !segmentDisplay

    /**
     * Both sources have to agree: a modal needs a layer to draw on and a link willing to carry it.
     *
     * The panel describes what it can draw, the BTU bitmask describes what the link accepts, and
     * the stricter of the two wins. Deriving this from the panel alone would push a modal at a
     * link that never declared POP_UP_DISPLAY.
     */
    val supportsModals: Boolean
        get() = supportsColor && declaredCapabilities.contains(CAP_POP_UP_DISPLAY)

    /** A cluster that declares nothing is written pages too, because nobody has said it cannot. */
    val supportsPages: Boolean
        get() = declaredCapabilities.isEmpty() || CAP_MYSTERY_BOX in declaredCapabilities

    companion object {
        const val CAP_INDICATOR = 0x01       // Bit 0
        const val CAP_POP_UP_DISPLAY = 0x02  // Bit 1
        const val CAP_MYSTERY_BOX = 0x04     // Bit 2

        /**
         * Permissive baseline used before any motorcycle connects. Full colour and every layer, so
         * nothing is degraded until a cluster has actually been identified.
         */
        val Permissive = VehicleCapabilities(
            segmentDisplay = false,
            declaredCapabilities = setOf(CAP_INDICATOR, CAP_POP_UP_DISPLAY, CAP_MYSTERY_BOX)
        )

        /** Decodes the `DisplayCapability` characteristic bitmask. */
        fun declaredFrom(displayCapability: ByteArray): Set<Int> {
            if (displayCapability.isEmpty()) return emptySet()
            val mask = displayCapability[0].toInt() and 0xFF
            val capabilities = mutableSetOf<Int>()
            if ((mask and CAP_INDICATOR) != 0) capabilities.add(CAP_INDICATOR)
            if ((mask and CAP_POP_UP_DISPLAY) != 0) capabilities.add(CAP_POP_UP_DISPLAY)
            if ((mask and CAP_MYSTERY_BOX) != 0) capabilities.add(CAP_MYSTERY_BOX)
            return capabilities
        }

        fun from(vehicle: KnownVehicle) = VehicleCapabilities(
            segmentDisplay = vehicle.clusterDisplay == ClusterDisplay.SEGMENT,
            declaredCapabilities = declaredFrom(vehicle.vehicleInfo.displayCapability),
            // RESERVED is what a CB650R declares, the one pad whose gestures were checked.
            fourWayPad = vehicle.vehicleInfo.switchType == SwitchType.RESERVED,
            measured = MeasuredCluster.of(vehicle),
            quirks = ClusterQuirks.of(vehicle.vehicleInfo.seriesCode)
        )
    }
}

/**
 * Updated by the connection orchestrator right after reading vehicle identity and reset to
 * [VehicleCapabilities.Permissive] upon disconnect.
 */
class VehicleCapabilitiesHolder {
    private val _state = MutableStateFlow(VehicleCapabilities.Permissive)
    val state: StateFlow<VehicleCapabilities> = _state.asStateFlow()
    val capabilities: StateFlow<VehicleCapabilities> get() = state

    /** The motorcycle [state] describes, or null while none is connected. */
    @Volatile
    var vehicleAddress: String? = null
        private set

    fun adopt(vehicle: KnownVehicle) {
        val adopted = VehicleCapabilities.from(vehicle)
        // Before the state, which is what wakes whoever reads this.
        vehicleAddress = vehicle.macAddress
        _state.value = adopted
        // Logged at info because it is the only evidence, in a garage with one shot at a session,
        // that degradation was in force before the first frame went out. It has to appear above
        // "Starting projection engine loop" in the trace; below it means the frame beat the policy.
        Log.i(
            "Cluster capabilities for %s: display=%s declared=%s color=%s modals=%s measured=%s",
            DeviceAlias.of(vehicle.macAddress),
            vehicle.clusterDisplay,
            adopted.declaredCapabilities.joinToString(",") { "0x" + it.toString(16).uppercase().padStart(2, '0') },
            adopted.supportsColor,
            adopted.supportsModals,
            adopted.measured
        )
    }

    fun reset() {
        vehicleAddress = null
        _state.value = VehicleCapabilities.Permissive
    }
}
