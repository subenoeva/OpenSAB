package com.opensab.app.ui.maintenance

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.rides.FakeRideLibrary
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.store.SegmentMileage
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class MaintenanceViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val one = "02:00:00:00:00:01"
    private val two = "02:00:00:00:00:02"
    private val store = FakeMaintenanceStore()
    private val library = FakeRideLibrary(
        listOf(FakeRideLibrary.ride("a").let { ride ->
            // Closed after the count starts, at the end of the ride "live" shows.
            val mileage = listOf(SegmentMileage("s-a", one, 50_000.0, Instant.parse("2026-03-01T18:00:01Z").toEpochMilli()))
            ride.copy(document = ride.document.copy(vehicleAddress = one, mileage = mileage))
        })
    )

    private var live: LiveRide? = null

    private suspend fun TestScope.viewModel(): MaintenanceViewModel {
        val vehicles = InMemoryVehicleRepository()
        val info = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.TYPE_B, 3, "RH10", DestinationId.EU)
        listOf(one, two).forEach { vehicles.saveVehicle(KnownVehicle(macAddress = it, displayName = "Bike $it", vehicleInfo = info)) }
        val clock = Clock.fixed(Instant.parse("2026-03-01T18:00:00Z"), ZoneOffset.UTC)
        val viewModel = MaintenanceViewModel(store, library, vehicles, FakeSettingsRepository(), clock, { live })
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel
    }

    private fun MaintenanceViewModel.bike(address: String) = uiState.value.bikes.first { it.address == address }.maintenance

    @Test
    fun everyBikeStartsOffAndNothingIsStored() = runTest {
        val viewModel = viewModel()
        assertEquals(2, viewModel.uiState.value.bikes.size)
        assertTrue(viewModel.uiState.value.bikes.none { it.maintenance.enabled })
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, false))
        runCurrent()
        assertTrue(store.state.value.isEmpty())
    }

    @Test
    fun turningOneBikeOnLeavesTheOtherAlone() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, true))
        runCurrent()
        assertTrue(viewModel.bike(one).enabled)
        assertEquals(0.0, viewModel.bike(one).odometerMeters, 0.001)
        assertFalse(viewModel.bike(two).enabled)
    }

    @Test
    fun aReadingDuringARideCountsOnlyWhatIsLeftOfIt() = runTest {
        live = LiveRide("s-a", 0, 40_000.0, LiveRideStatus.RECORDING)
        val viewModel = viewModel()
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, true))
        viewModel.sendIntent(MaintenanceUiIntent.SetOdometer(one, 24_000_000.0))
        viewModel.sendIntent(MaintenanceUiIntent.MarkDone(one, MaintenanceKind.CHAIN))
        runCurrent()
        assertEquals(24_010_000.0, viewModel.bike(one).odometerMeters, 0.001)
        assertEquals(24_010_000.0, viewModel.bike(one).task(MaintenanceKind.CHAIN).doneAtMeters, 0.001)
    }

    @Test
    fun turningItOffAndOnKeepsWhatWasSet() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, true))
        viewModel.sendIntent(MaintenanceUiIntent.SetOdometer(one, 24_000_000.0))
        viewModel.sendIntent(MaintenanceUiIntent.Edit(one, MaintenanceKind.CHAIN) { it.copy(everyMeters = 500_000.0) })
        runCurrent()
        val before = viewModel.bike(one)
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, false))
        viewModel.sendIntent(MaintenanceUiIntent.SetEnabled(one, true))
        runCurrent()
        assertEquals(before, viewModel.bike(one))
        assertEquals(500_000.0, before.task(MaintenanceKind.CHAIN).everyMeters!!, 0.001)
    }

    @Test
    fun aFieldLeftAloneKeepsTheStoredMetres() {
        val miles = RideDistanceUnit.MILES
        assertEquals("497", MaintenanceText.field(800_000.0, miles))
        assertEquals(800_000.0, MaintenanceText.meters("497", 800_000.0, miles)!!, 0.0)
        assertEquals(804_672.0, MaintenanceText.meters("500", 800_000.0, miles)!!, 0.01)
        assertNull(MaintenanceText.meters("", 800_000.0, miles))
        assertEquals("1234567", MaintenanceText.digits("1.234.567,89", 7))
        assertEquals("24,310 km", MaintenanceText.distance(24_310_400.0, RideDistanceUnit.KILOMETERS, Locale.UK))
    }

    @Test
    fun theDatePickerRoundTripsADay() = assertEquals(20_513L, MaintenanceText.epochDay(MaintenanceText.pickerMillis(20_513L)))
}
