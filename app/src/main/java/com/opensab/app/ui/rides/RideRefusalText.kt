package com.opensab.app.ui.rides

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.domain.ride.store.RideRefusal

@StringRes
fun RideRefusal.messageRes(): Int = when (this) {
    RideRefusal.DELETE -> R.string.rides_delete_failed
    RideRefusal.REARRANGE -> R.string.rides_change_failed
}
