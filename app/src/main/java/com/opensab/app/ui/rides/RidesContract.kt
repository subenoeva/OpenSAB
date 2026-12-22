package com.opensab.app.ui.rides

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.settings.RideDistanceUnit
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset

data class RidesUiState(
    val loaded: Boolean = false,
    val months: List<RideMonth> = emptyList(),
    val header: RidesHeader = RidesHeader(RideTotals(), RideTotals()),
    val vehicles: List<String> = emptyList(),
    val filter: RideFilter = RideFilter(),
    val query: String = "",
    val selection: Set<String> = emptySet(),
    val unit: RideDistanceUnit = RideDistanceUnit.KILOMETERS,
    val zone: ZoneId = ZoneOffset.UTC,
    val live: LiveRide? = null,
    val logEnabled: Boolean = true,
    /** Rides of an import that are kept aside: their place in the log is taken. */
    val waiting: Int = 0,
    /** True when the log is empty before any filter: the screen explains what the log is. */
    val noRidesAtAll: Boolean = true,
) {
    val selecting: Boolean get() = selection.isNotEmpty()
    val showVehicle: Boolean get() = vehicles.size > 1
}

sealed interface RidesUiIntent {
    data class Open(val rideId: String) : RidesUiIntent
    data class ToggleSelection(val rideId: String) : RidesUiIntent
    data object ClearSelection : RidesUiIntent
    data class SetQuery(val query: String) : RidesUiIntent
    data class SetFilter(val filter: RideFilter) : RidesUiIntent
    data object DeleteSelected : RidesUiIntent
    data object ExportSelected : RidesUiIntent
    data object OpenStats : RidesUiIntent
}

sealed interface RidesUiEvent {
    data class NavigateToDetail(val rideId: String) : RidesUiEvent
    data object NavigateToStats : RidesUiEvent
    data class Share(val file: File, val mime: String) : RidesUiEvent
    data object ExportFailed : RidesUiEvent
}

/** What a card needs; [document] stays for the detail and the thumbnail. */
