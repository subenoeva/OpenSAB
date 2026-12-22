package com.opensab.app.ui.maintenance

import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.maintenance.RidingMark
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException

/** [MaintenanceStore] in memory. */
class FakeMaintenanceStore(vararg bikes: Pair<String, BikeMaintenance>) : MaintenanceStore {
    val state = MutableStateFlow(mapOf(*bikes))
    override val bikes = state

    var mark: RidingMark? = null

    /** Every write fails, as with a full disk. */
    var failing = false

    override suspend fun ridingMark(): RidingMark? = mark

    override suspend fun setRidingMark(mark: RidingMark) {
        this.mark = mark
    }

    override suspend fun update(address: String, transform: (BikeMaintenance?) -> BikeMaintenance?) {
        if (failing) throw IOException("No space left")
        transform(state.value[address])?.let { state.value += address to it }
    }
}
