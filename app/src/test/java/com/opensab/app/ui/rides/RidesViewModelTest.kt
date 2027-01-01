package com.opensab.app.ui.rides

import app.cash.turbine.test
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.app.source.ride.IdleRideRecorder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipFile

@OptIn(ExperimentalCoroutinesApi::class)
class RidesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val library = FakeRideLibrary(listOf(FakeRideLibrary.ride("a", 0, "Costa"), FakeRideLibrary.ride("b", 30)))
    private val files = TempRideExportFiles()
    private val clock = Clock.fixed(Instant.ofEpochMilli(FakeRideLibrary.START), ZoneOffset.UTC)

    private fun viewModel(recorder: RideRecorder = IdleRideRecorder.create(), library: RideLibrary = this.library) =
        RidesViewModel(library, FakeSettingsRepository(), recorder, files, clock)

    @Test
    fun theLogIsGroupedAndTotalled() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = expectMostRecentItem()
            assertEquals(2, state.months.flatMap { it.rides }.size)
            assertEquals(2, state.header.month.rides)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The field is drawn from it, and the next letter goes after the ones it has. */
    @Test
    fun whatIsSearchedForIsKnownBeforeTheNextLetterAndFiltersTheList() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            for (length in 1..200) {
                viewModel.sendIntent(RidesUiIntent.SetQuery("x".repeat(length)))
                assertEquals(length, viewModel.query.value.length)
            }
            viewModel.sendIntent(RidesUiIntent.SetQuery("Costa"))
            runCurrent()
            val state = expectMostRecentItem()
            assertEquals("Costa", state.query)
            assertEquals(listOf("a"), state.months.flatMap { it.rides }.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun ridesKeptAsideByAnImportAreAnnounced() = runTest {
        library.waiting.value = 2
        val viewModel = viewModel()
        viewModel.uiState.test {
            assertEquals(2, expectMostRecentItem().waiting)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun tappingARideOpensIt() = runTest {
        val viewModel = viewModel()
        viewModel.uiEvents.test {
            viewModel.sendIntent(RidesUiIntent.Open("a"))
            assertEquals(RidesUiEvent.NavigateToDetail("a"), awaitItem())
        }
    }

    @Test
    fun aLongPressStartsASelectionThatTapsThenToggle() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RidesUiIntent.ToggleSelection("a"))
        runCurrent()
        viewModel.sendIntent(RidesUiIntent.Open("b"))
        runCurrent()

        assertEquals(setOf("a", "b"), viewModel.uiState.value.selection)
    }

    @Test
    fun deletingTheSelectionSendsOneDeletePerRideAndClearsIt() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RidesUiIntent.ToggleSelection("a"))
        viewModel.sendIntent(RidesUiIntent.ToggleSelection("b"))
        viewModel.sendIntent(RidesUiIntent.DeleteSelected)
        runCurrent()

        assertEquals(setOf(RideCommand.Delete("a"), RideCommand.Delete("b")), library.commands.toSet())
        assertEquals(emptySet<String>(), viewModel.uiState.value.selection)
        assertEquals("deleting is deleting: no exported copy stays behind", 1, files.cleared)
    }

    @Test
    fun exportingTwoRidesSharesOneZip() = runTest {
        val viewModel = viewModel()
        viewModel.uiEvents.test {
            viewModel.sendIntent(RidesUiIntent.ToggleSelection("a"))
            viewModel.sendIntent(RidesUiIntent.ToggleSelection("b"))
            viewModel.sendIntent(RidesUiIntent.ExportSelected)

            val share = awaitItem() as RidesUiEvent.Share
            assertEquals("application/zip", share.mime)
            assertTrue(share.file.length() > 0)
        }
    }

    @Test
    fun exportingOneRideSharesItsGpx() = runTest {
        val viewModel = viewModel()
        viewModel.uiEvents.test {
            viewModel.sendIntent(RidesUiIntent.ToggleSelection("a"))
            viewModel.sendIntent(RidesUiIntent.ExportSelected)

            val share = awaitItem() as RidesUiEvent.Share
            assertEquals("application/gpx+xml", share.mime)
            assertTrue(share.file.readText().contains("<name>Costa</name>"))
        }
    }

    /** The export loads by id, without asking the list: with the real store, a ride on trial is not there. */
    @Test
    fun exportingARideOnTrialByItsIdWritesNoRoute() = runTest {
        val store = FileRideStore(folder.root.resolve("rides"), backgroundScope) { "hidden" }
        store.submit(RideCommand.Open("s", 1, "F8:55", null, FakeRideLibrary.START, 0, onTrial = true))
        val fixes = (0 until 5).map { Fix(FakeRideLibrary.START + it * 1_000L, 42.5 + it * 0.001, -8.8) }
        store.submit(RideCommand.Append("s", fixes, emptyList()))
        store.flush()
        assertTrue(folder.root.resolve("rides/.trials/hidden/ride.json").exists())

        val viewModel = viewModel(library = store)
        viewModel.uiEvents.test {
            viewModel.sendIntent(RidesUiIntent.ToggleSelection("hidden"))
            viewModel.sendIntent(RidesUiIntent.ExportSelected)

            val share = awaitItem() as RidesUiEvent.Share
            assertEquals("application/zip", share.mime)
            ZipFile(share.file).use { zip ->
                val entry = zip.entries().toList().single()
                assertEquals("rides.csv", entry.name)
                assertEquals("only the heading", 1, zip.getInputStream(entry).bufferedReader().readLines().size)
            }
        }
    }
}
