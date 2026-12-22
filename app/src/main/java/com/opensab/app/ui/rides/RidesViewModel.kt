package com.opensab.app.ui.rides

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.export.RideExportFormat
import com.opensab.domain.ride.export.RideExporter
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.SettingsRepository
import com.opensab.logging.Log
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

@HiltViewModel
class RidesViewModel @Inject constructor(
    private val library: RideLibrary,
    private val settingsRepository: SettingsRepository,
    rideRecorder: RideRecorder,
    private val exportFiles: RideExportFiles,
    private val clock: Clock,
) : BaseViewModel<RidesUiState, RidesUiIntent, RidesUiEvent>(RidesUiState(zone = clock.zone)) {

    private val view = MutableStateFlow(Triple(RideFilter(), "", emptySet<String>()))

    init {
        viewModelScope.launch {
            combine(library.rides, settingsRepository.settingsFlow, rideRecorder.live, view, library.waiting) { rides, settings, live, (filter, query, selection), waiting ->
                val zone = clock.zone
                val known = rides.map { it.id }.toSet()
                RidesUiState(
                    loaded = true,
                    months = RidesPresentation.months(rides, zone, filter, query),
                    header = RidesPresentation.header(rides, zone, LocalDate.now(clock)),
                    vehicles = RidesPresentation.vehicles(rides),
                    filter = filter,
                    query = query,
                    selection = selection.intersect(known),
                    unit = settings.rides.distanceUnit,
                    zone = zone,
                    live = live,
                    logEnabled = settings.rides.enabled,
                    waiting = waiting,
                    noRidesAtAll = rides.isEmpty(),
                )
            }.whileSubscribed().collect { state -> updateState { state } }
        }
    }

    override suspend fun handleIntent(intent: RidesUiIntent) {
        when (intent) {
            is RidesUiIntent.Open ->
                if (view.value.third.isNotEmpty()) toggle(intent.rideId) else sendEvent(RidesUiEvent.NavigateToDetail(intent.rideId))
            is RidesUiIntent.ToggleSelection -> toggle(intent.rideId)
            RidesUiIntent.ClearSelection -> setSelection(emptySet())
            is RidesUiIntent.SetQuery -> view.value = view.value.copy(second = intent.query)
            is RidesUiIntent.SetFilter -> view.value = view.value.copy(first = intent.filter)
            RidesUiIntent.DeleteSelected -> {
                view.value.third.forEach { library.submit(RideCommand.Delete(it)) }
                exportFiles.clear()
                setSelection(emptySet())
            }
            RidesUiIntent.ExportSelected -> export(view.value.third)
            RidesUiIntent.OpenStats -> sendEvent(RidesUiEvent.NavigateToStats)
        }
    }

    private fun toggle(rideId: String) {
        val current = view.value.third
        setSelection(if (rideId in current) current - rideId else current + rideId)
    }

    private fun setSelection(selection: Set<String>) {
        view.value = view.value.copy(third = selection)
        updateState { copy(selection = selection) }
    }

    private suspend fun export(ids: Set<String>) {
        if (ids.isEmpty()) return
        val settings = settingsRepository.getSettings().rides
        val zone = clock.zone
        try {
            val event = withContext(Dispatchers.IO) {
                val rides = ids.mapNotNull { library.load(it) }
                if (rides.size == 1) {
                    val ride = rides.single()
                    val file = exportFiles.file(RideExporter.fileName(ride, RideExportFormat.GPX.extension, settings, zone))
                    file.writeText(RideExporter.write(ride, RideExportFormat.GPX, settings, zone))
                    RidesUiEvent.Share(file, RideExportFormat.GPX.mimeType)
                } else {
                    val file = exportFiles.file("OpenSAB rides.zip")
                    file.outputStream().use { RideExporter.writeLogZip(rides, settings, zone, it) }
                    RidesUiEvent.Share(file, ShareRide.ZIP_MIME)
                }
            }
            Log.i("Exported %d ride(s)", ids.size)
            setSelection(emptySet())
            sendEvent(event)
        } catch (failure: IOException) {
            Log.e(failure, "Ride export failed")
            sendEvent(RidesUiEvent.ExportFailed)
        }
    }
}
