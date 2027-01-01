package com.opensab.app.ui.rides

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.ride.RideGnssMode
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.PrivateZone
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import com.opensab.domain.ride.store.RideRetention
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideSettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository()
    private val library = FakeRideLibrary(listOf(FakeRideLibrary.ride("a")))
    private val exportFiles = TempRideExportFiles()

    private fun kotlinx.coroutines.test.TestScope.viewModel(): RideSettingsViewModel {
        val viewModel = RideSettingsViewModel(settings, library, diskUsage = { 4_096L }, exportFiles = exportFiles)
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel
    }

    @Test
    fun theStateShowsTheSettingsTheCountAndTheDisk() = runTest {
        val state = viewModel().uiState.value

        assertEquals(RideSettings(), state.settings)
        assertEquals(1, state.rideCount)
        assertEquals(4_096L, state.diskBytes)
    }

    @Test
    fun aChangeIsWrittenToTheSettings() = runTest {
        val viewModel = viewModel()

        viewModel.sendIntent(RideSettingsUiIntent.Update { it.copy(enabled = false, gnssMode = RideGnssMode.SAVER) })
        runCurrent()

        assertEquals(RideSettings(enabled = false, gnssMode = RideGnssMode.SAVER), settings.getSettings().rides)
    }

    /** What is on trial is looked at again by `ShortRideReview`, whoever changes the setting. */
    @Test
    fun theMinimumIsSavedAndSendsNothing() = runTest {
        val viewModel = viewModel()

        for (minimum in listOf(RideMinimumDistance.MEDIUM, RideMinimumDistance.OFF)) {
            viewModel.sendIntent(RideSettingsUiIntent.Update { it.copy(minimumDistance = minimum) })
            runCurrent()
            assertEquals(minimum, settings.getSettings().rides.minimumDistance)
        }

        assertEquals(emptyList<RideCommand>(), library.commands)
    }

    @Test
    fun aZoneCanBeRemoved() = runTest {
        val zone = PrivateZone(42.5, -8.8, 300)
        settings.updateSettings { it.copy(rides = it.rides.copy(privateZones = listOf(zone))) }
        val viewModel = viewModel()

        viewModel.sendIntent(RideSettingsUiIntent.RemoveZone(zone))
        runCurrent()

        assertEquals(emptyList<PrivateZone>(), settings.getSettings().rides.privateZones)
    }

    @Test
    fun deletingTheWholeLogSendsOneCommand() = runTest {
        val viewModel = viewModel()

        viewModel.sendIntent(RideSettingsUiIntent.DeleteAll)
        runCurrent()

        assertEquals(listOf<RideCommand>(RideCommand.DeleteAll), library.commands)
        assertEquals(1, exportFiles.cleared)
    }
    @Test
    fun onlyAShorterRetentionAsksFirst() {
        assertEquals(true, RetentionChange.deletes(RideRetention.FOREVER, RideRetention.ONE_YEAR))
        assertEquals(true, RetentionChange.deletes(RideRetention.TWO_YEARS, RideRetention.ONE_YEAR))
        assertEquals(false, RetentionChange.deletes(RideRetention.ONE_YEAR, RideRetention.TWO_YEARS))
        assertEquals(false, RetentionChange.deletes(RideRetention.ONE_YEAR, RideRetention.FOREVER))
        assertEquals(false, RetentionChange.deletes(RideRetention.ONE_YEAR, RideRetention.ONE_YEAR))
    }
}
