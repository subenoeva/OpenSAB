package com.opensab.cluster

import com.opensab.sab.session.vehicle.ClusterQuirks
import com.opensab.sab.session.vehicle.VehicleCapabilities
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The motorcycle that is connected turns out to have [quirks]. By reflection because no series has any yet,
 * and the holder takes them from nowhere but the table.
 */
internal fun VehicleCapabilitiesHolder.pretend(quirks: ClusterQuirks) {
    val field = VehicleCapabilitiesHolder::class.java.getDeclaredField("_state").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (field.get(this) as MutableStateFlow<VehicleCapabilities>).update { it.copy(quirks = quirks) }
}
