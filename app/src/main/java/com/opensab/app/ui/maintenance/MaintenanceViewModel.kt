package com.opensab.app.ui.maintenance

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.maintenance.MaintenanceTask
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/** The ride being recorded now, if any. */
fun interface LiveRideSource {
    fun current(): LiveRide?
}

/** One paired bike; [maintenance] is off, with no tasks, for a bike never set up. */
data class MaintenanceBikeUi(val address: String, val name: String, val maintenance: BikeMaintenance)

data class MaintenanceUiState(
    val loaded: Boolean = false,
    val bikes: List<MaintenanceBikeUi> = emptyList(),
    val unit: RideDistanceUnit = RideDistanceUnit.KILOMETERS,
    val rideLogOn: Boolean = true,
    val today: LocalDate = LocalDate.ofEpochDay(0),
)

sealed interface MaintenanceUiIntent {
    data class SetEnabled(val address: String, val enabled: Boolean) : MaintenanceUiIntent
    data class SetOdometer(val address: String, val meters: Double) : MaintenanceUiIntent
    data class MarkDone(val address: String, val kind: MaintenanceKind) : MaintenanceUiIntent

    /** Applied to the task as stored, so what the rider did not touch is never overwritten. */
    data class Edit(val address: String, val kind: MaintenanceKind, val transform: (MaintenanceTask) -> MaintenanceTask) : MaintenanceUiIntent
    data object Back : MaintenanceUiIntent
}

sealed interface MaintenanceUiEvent {
    data object NavigateBack : MaintenanceUiEvent
}

@HiltViewModel
class MaintenanceViewModel @Inject constructor(
    private val store: MaintenanceStore,
    private val library: RideLibrary,
    vehicles: VehicleRepository,
    settings: SettingsRepository,
    private val clock: Clock,
    private val liveRide: LiveRideSource,
) : BaseViewModel<MaintenanceUiState, MaintenanceUiIntent, MaintenanceUiEvent>(MaintenanceUiState()) {

    init {
        viewModelScope.launch {
            combine(vehicles.vehiclesFlow, store.bikes, settings.settingsFlow) { paired, bikes, app ->
                MaintenanceUiState(
                    loaded = true,
                    bikes = paired.map { MaintenanceBikeUi(it.macAddress, it.displayName, bikes[it.macAddress] ?: BikeMaintenance()) },
                    unit = app.rides.distanceUnit,
                    rideLogOn = app.rides.enabled,
                    today = LocalDate.now(clock),
                )
            }.whileSubscribed().collect { state -> updateState { state } }
        }
    }

    override suspend fun handleIntent(intent: MaintenanceUiIntent) {
        when (intent) {
            is MaintenanceUiIntent.SetEnabled -> setEnabled(intent.address, intent.enabled)
            is MaintenanceUiIntent.SetOdometer -> {
                // What is already in the log is in the reading too.
                catchUp(intent.address)
                store.update(intent.address) { it?.withReading(intent.meters, clock.millis(), liveRide.current()) }
            }
            is MaintenanceUiIntent.MarkDone -> {
                catchUp(intent.address)
                store.update(intent.address) { it?.markDone(intent.kind, LocalDate.now(clock)) }
            }
            is MaintenanceUiIntent.Edit -> store.update(intent.address) { it?.edit(intent.kind, intent.transform) }
            MaintenanceUiIntent.Back -> sendEvent(MaintenanceUiEvent.NavigateBack)
        }
    }

    private suspend fun catchUp(address: String) {
        library.flush()
        store.update(address) { it?.reconcile(address, library.rides.value, library.pendingMileage.value) }
    }

    private suspend fun setEnabled(address: String, enabled: Boolean) {
        store.update(address) { bike ->
            bike?.copy(enabled = enabled)
                ?: if (enabled) BikeMaintenance.start(LocalDate.now(clock), clock.millis(), liveRide.current()) else null
        }
    }
}
