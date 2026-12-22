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

    /** Only the riding mark cannot be written. */
    var markFailing = false

    /** Runs once, before the next update: what happens while someone waits for the disk. */
    var beforeUpdate: (suspend () -> Unit)? = null

    /** Runs every time, after the mark has been read and before whoever asked gets it. */
    var afterMarkRead: suspend () -> Unit = {}

    override suspend fun ridingMark(): RidingMark? = mark.also { afterMarkRead() }

    override suspend fun setRidingMark(mark: RidingMark) {
        if (markFailing) throw IOException("No space left")
        this.mark = mark
    }

    override suspend fun update(address: String, transform: (BikeMaintenance?) -> BikeMaintenance?) {
        beforeUpdate?.let {
            beforeUpdate = null
            it()
        }
        if (failing) throw IOException("No space left")
        transform(state.value[address])?.let { state.value += address to it }
    }
}
