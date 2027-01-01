package com.opensab.domain.ai

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.ShortRidePolicy
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class AutoRideSummaryCoordinatorTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun generatesAndPersistsTitleAndSummaryForQualifyingRide() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(
            suggestion = RideSummarySuggestion("Ruta de tarde", "14,6 km en 15 min a 57 km/h."),
        )
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true)))
        val notified = mutableListOf<RideDocument>()

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es-ES" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = { notified += it },
        )
        coordinator.start()
        runCurrent()

        val ride = sampleRide(id = "r1", distanceMeters = 14_600.0, movingMillis = 900_000L)
        library.emitSaved(ride)
        runCurrent()

        assertEquals(1, engine.rideCalls)
        assertEquals("Ruta de tarde", library.rides.value.first().title)
        assertEquals("14,6 km en 15 min a 57 km/h.", library.rides.value.first().notes)
        assertEquals(1, notified.size)
        assertEquals("Ruta de tarde", notified.first().title)
        assertTrue(coordinator.generatingRideIds.value.isEmpty())
    }

    @Test
    fun ignoresShortGarageSessions() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(RideSummarySuggestion("Should not run", "No"))
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true)))

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es-ES" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = {},
        )
        coordinator.start()
        runCurrent()

        library.emitSaved(sampleRide(id = "short-dist", distanceMeters = 300.0, movingMillis = 300_000L))
        library.emitSaved(sampleRide(id = "short-time", distanceMeters = 2_000.0, movingMillis = 60_000L))
        runCurrent()

        assertEquals(0, engine.rideCalls)
    }

    /** With the real store: what the filter leaves out never gets as far as the model. */
    @Test
    fun aRideThatIsNotKeptIsNotSummarised() = runTest {
        suspend fun callsWith(policy: ShortRidePolicy, name: String): Pair<Int, Int> {
            val store = FileRideStore(folder.root.resolve(name), backgroundScope, shortRides = { policy }) { "r" }
            val engine = FakeLocalAiEngine(RideSummarySuggestion("Title", "Summary"))
            AutoRideSummaryCoordinator(
                library = store,
                engine = engine,
                settingsRepository = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true))),
                scope = backgroundScope,
                languageTagProvider = { "es-ES" },
                zoneProvider = { ZoneOffset.UTC },
                onAutoSummarySaved = {},
            ).start()
            runCurrent()
            store.submit(RideCommand.Open("s", 1, "F8:55", null, T0, 0, onTrial = true))
            store.submit(RideCommand.Append("s", (0..20).map { fixAt(it * 9L, east(LatLon(42.5, -8.8), it * 100.0), speed = 11.0) }, emptyList()))
            store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 180_000, canBeShort = true))
            store.flush()
            runCurrent()
            return store.rides.value.size to engine.rideCalls
        }

        assertEquals(0 to 0, callsWith(ShortRidePolicy.AtLeast(5_000.0, 0), "filtered"))
        assertEquals(1 to 1, callsWith(ShortRidePolicy.KeepAll, "whole"))
    }

    @Test
    fun skipsWhenAiOrRideSummariesDisabledOrModelNotInstalled() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(RideSummarySuggestion("Title", "Summary"))
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = false, rideSummaries = true)))

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es-ES" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = {},
        )
        coordinator.start()
        runCurrent()

        library.emitSaved(sampleRide(id = "r1"))
        runCurrent()
        assertEquals(0, engine.rideCalls)

        settings.current = AppSettings(ai = AiSettings(enabled = true, rideSummaries = true))
        engine.stateFlow.value = AiModelState.NotInstalled
        library.emitSaved(sampleRide(id = "r2"))
        runCurrent()
        assertEquals(0, engine.rideCalls)
    }

    @Test
    fun neverOverwritesManuallyNamedOrSummarizedRide() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(RideSummarySuggestion("Auto", "Auto summary"))
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true)))

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es-ES" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = {},
        )
        coordinator.start()
        runCurrent()

        library.emitSaved(sampleRide(id = "manual", title = "Costa de O Salnés"))
        runCurrent()

        assertEquals(0, engine.rideCalls)
        assertEquals("Costa de O Salnés", library.rides.value.first().title)
    }

    @Test
    fun regeneratesMergedRideWhenDistanceGrowsSignificantlyAndWasNotManuallyEdited() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(RideSummarySuggestion("Tramo 1", "Resumen 1"))
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true)))

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es-ES" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = {},
        )
        coordinator.start()
        runCurrent()

        library.emitSaved(sampleRide(id = "r1", distanceMeters = 10_000.0, movingMillis = 600_000L))
        runCurrent()
        assertEquals(1, engine.rideCalls)

        // Merged segment grows distance by +50% (> 25% threshold) -> regenerates.
        engine.suggestion = RideSummarySuggestion("Ruta completa", "Resumen completo")
        val merged = library.rides.value.first().let {
            it.copy(summary = it.summary!!.copy(distanceMeters = 15_000.0, movingMillis = 900_000L))
        }
        library.emitSaved(merged)
        runCurrent()

        assertEquals(2, engine.rideCalls)
        assertEquals("Ruta completa", library.rides.value.first().title)
        assertEquals("Resumen completo", library.rides.value.first().notes)
    }

    @Test
    fun omitsRenameWhenModelReturnsBlankTitle() = runTest {
        val library = FakeRideLibrary()
        val engine = FakeLocalAiEngine(RideSummarySuggestion("   ", "Solo resumen válido."))
        val settings = FakeSettingsRepository(AppSettings(ai = AiSettings(enabled = true, rideSummaries = true)))

        val coordinator = AutoRideSummaryCoordinator(
            library = library,
            engine = engine,
            settingsRepository = settings,
            scope = backgroundScope,
            languageTagProvider = { "es" },
            zoneProvider = { ZoneOffset.UTC },
            onAutoSummarySaved = {},
        )
        coordinator.start()
        runCurrent()

        library.emitSaved(sampleRide(id = "r1"))
        runCurrent()

        assertEquals(null, library.rides.value.first().title)
        assertEquals("Solo resumen válido.", library.rides.value.first().notes)
    }

    private fun sampleRide(
        id: String,
        distanceMeters: Double = 12_000.0,
        movingMillis: Long = 600_000L,
        title: String? = null,
        notes: String = "",
    ): RideDocument = RideDocument(
        id = id,
        segmentIds = listOf("seg-$id"),
        vehicleName = "Honda 0536",
        title = title,
        notes = notes,
        summary = RideSummary(
            summaryVersion = 1,
            startMillis = 1_797_090_000_000L,
            endMillis = 1_797_090_000_000L + movingMillis,
            durationMillis = movingMillis,
            movingMillis = movingMillis,
            distanceMeters = distanceMeters,
            averageSpeedMps = 15.0,
            averageMovingSpeedMps = 15.0,
            maxSpeedMps = 28.0,
        ),
    )

    private class FakeRideLibrary : RideLibrary {
        private val _rides = MutableStateFlow<List<RideDocument>>(emptyList())
        override val rides: StateFlow<List<RideDocument>> = _rides.asStateFlow()
        override val waiting: StateFlow<Int> = MutableStateFlow(0)
        private val _saved = MutableSharedFlow<RideDocument>(extraBufferCapacity = 16)
        override val saved: SharedFlow<RideDocument> = _saved.asSharedFlow()

        fun emitSaved(ride: RideDocument) {
            _rides.value = _rides.value.filterNot { it.id == ride.id } + ride
            _saved.tryEmit(ride)
        }

        override fun submit(command: RideCommand) {
            when (command) {
                is RideCommand.Rename -> _rides.value = _rides.value.map {
                    if (it.id == command.rideId) it.copy(title = command.title) else it
                }
                is RideCommand.SetNotes -> _rides.value = _rides.value.map {
                    if (it.id == command.rideId) it.copy(notes = command.notes) else it
                }
                else -> Unit
            }
        }

        override suspend fun load(rideId: String): LoadedRide? = null
        override suspend fun flush() = Unit
    }

    private class FakeLocalAiEngine(
        var suggestion: RideSummarySuggestion?,
    ) : LocalAiEngine {
        val stateFlow = MutableStateFlow<AiModelState>(AiModelState.Installed("OpenSAB Assist 0.5B v1", 500_000_000L))
        override val modelState: StateFlow<AiModelState> = stateFlow.asStateFlow()
        var rideCalls: Int = 0

        override suspend fun summarizeMessage(sender: String, body: String): String? = null
        override suspend fun suggestQuickReplies(sender: String, body: String): List<String>? = null
        override suspend fun summarizeRide(input: RideAiInput, languageTag: String): RideSummarySuggestion? {
            rideCalls++
            return suggestion
        }
        override suspend fun healthCheck(): Long? = 100L
        override fun requestPreload() = Unit
        override fun setSessionActive(active: Boolean) = Unit
        override fun requestUnload() = Unit
    }

    private class FakeSettingsRepository(initial: AppSettings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        var current: AppSettings
            get() = flow.value
            set(value) { flow.value = value }

        override val settingsFlow: Flow<AppSettings> = flow
        override suspend fun getSettings(): AppSettings = flow.value
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            flow.value = transform(flow.value)
        }
        override suspend fun resetToDefaults() {
            flow.value = AppSettings()
        }
    }
}
