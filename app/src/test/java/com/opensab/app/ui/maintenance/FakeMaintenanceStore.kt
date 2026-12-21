package com.opensab.app.ui.maintenance

import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceStore
import kotlinx.coroutines.flow.MutableStateFlow

/** [MaintenanceStore] in memory. */
class FakeMaintenanceStore(vararg bikes: Pair<String, BikeMaintenance>) : MaintenanceStore {
    val state = MutableStateFlow(mapOf(*bikes))
    override val bikes = state

    override suspend fun update(address: String, transform: (BikeMaintenance?) -> BikeMaintenance?) {
        transform(state.value[address])?.let { state.value += address to it }
    }
}
