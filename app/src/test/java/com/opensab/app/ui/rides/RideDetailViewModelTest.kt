package com.opensab.app.ui.rides

import app.cash.turbine.test
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.domain.ride.export.RideExportFormat
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.SegmentDocument
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.PrivateZone
import com.opensab.domain.settings.SettingsRepository
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class RideDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val library = FakeRideLibrary(listOf(FakeRideLibrary.ride("a", 0, "Costa")))
    private val clock = Clock.fixed(Instant.ofEpochMilli(FakeRideLibrary.START), ZoneOffset.UTC)
    private val exportFiles = TempRideExportFiles()

    private val settings = FakeSettingsRepository()

    private val aiEngine = com.opensab.domain.ai.FakeLocalAiEngine()

    private fun TestScope.autoCoordinator(
        lib: com.opensab.domain.ride.store.RideLibrary = library,
        engine: com.opensab.domain.ai.LocalAiEngine = aiEngine,
    ) = com.opensab.domain.ai.AutoRideSummaryCoordinator(
        library = lib,
        engine = engine,
        settingsRepository = settings,
        scope = backgroundScope,
        languageTagProvider = { "es-ES" },
        zoneProvider = { ZoneOffset.UTC },
        onAutoSummarySaved = {},
    )

    private fun TestScope.viewModel(
        engine: com.opensab.domain.ai.LocalAiEngine = aiEngine,
        repository: SettingsRepository = settings,
    ): RideDetailViewModel {
        val viewModel = RideDetailViewModel("a", library, repository, exportFiles, clock, engine, autoCoordinator(library, engine))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel
    }

    @Test
    fun suggestAndApplyAiSummarySubmitsRenameAndSetNotes() = runTest {
        settings.updateSettings { it.copy(ai = com.opensab.domain.ai.AiSettings(enabled = true, rideSummaries = true)) }
        aiEngine.rideSummaryResult = com.opensab.domain.ai.RideSummarySuggestion("Salida revirada", "Buen ritmo y muchas curvas.")
        val vm = viewModel()

        assertTrue(vm.uiState.value.aiSummaryAvailable)
        vm.sendIntent(RideDetailUiIntent.SuggestAiSummary)
        runCurrent()

        assertEquals("Salida revirada", vm.uiState.value.aiSuggestion?.title)
        assertEquals(1, aiEngine.summarizeRideCalls)

        vm.sendIntent(RideDetailUiIntent.ApplyAiSummary("Salida revirada", "Buen ritmo y muchas curvas."))
        runCurrent()

        assertEquals(
            listOf(
                RideCommand.Rename("a", "Salida revirada"),
                RideCommand.SetNotes("a", "Buen ritmo y muchas curvas."),
            ),
            library.commands,
        )
    }

    @Test
    fun aRideSummaryThatNeverAnswersStopsTheSpinnerAndTellsTheRider() = runTest {
        settings.updateSettings { it.copy(ai = com.opensab.domain.ai.AiSettings(enabled = true, rideSummaries = true)) }
        aiEngine.rideSummaryResult = com.opensab.domain.ai.RideSummarySuggestion("Tarde", "Demasiado tarde.")
        aiEngine.rideSummaryDelayMs = Long.MAX_VALUE / 2
        val vm = viewModel()

        vm.uiEvents.test {
            vm.sendIntent(RideDetailUiIntent.SuggestAiSummary)
            runCurrent()
            assertTrue(vm.uiState.value.aiSummaryLoading)

            advanceTimeBy(com.opensab.domain.ai.AiLimits.RIDE_SUMMARY_UI_TIMEOUT_MS + 1)
            runCurrent()

            assertEquals(RideDetailUiEvent.AiSummaryFailed, awaitItem())
            assertEquals(false, vm.uiState.value.aiSummaryLoading)
            assertNull(vm.uiState.value.aiSuggestion)
        }
    }

    @Test
    fun theSuggestionIsInTheLanguageOfTheVoice() = runTest {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.FRENCH)
        try {
            val vm = viewModel()
            suspend fun written(cluster: String?, voice: String?): String? {
                settings.updateSettings { it.copy(clusterLanguageTag = cluster, voiceLanguageTag = voice) }
                vm.sendIntent(RideDetailUiIntent.SuggestAiSummary)
                runCurrent()
                return aiEngine.lastLanguageTag
            }
            assertEquals(listOf("fr", "pt", "de"), listOf(written(null, null), written("pt", null), written("pt", "de")))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun anOldRideKeepsItsWordsUntilTheSuggestionIsAccepted() = runTest {
        settings.updateSettings { it.copy(voiceLanguageTag = "de") }
        aiEngine.rideSummaryResult = com.opensab.domain.ai.RideSummarySuggestion("Küstenfahrt", "Viele Kurven.")
        val vm = viewModel()

        vm.sendIntent(RideDetailUiIntent.SuggestAiSummary)
        runCurrent()
        assertEquals("de", aiEngine.lastLanguageTag)
        assertEquals(emptyList<RideCommand>(), library.commands)

        vm.sendIntent(RideDetailUiIntent.ApplyAiSummary("Küstenfahrt", "Viele Kurven."))
        runCurrent()
        assertEquals(listOf(RideCommand.Rename("a", "Küstenfahrt"), RideCommand.SetNotes("a", "Viele Kurven.")), library.commands)
    }

    @Test
    fun askingTwiceWhileTheSettingsAreReadWritesOnce() = runTest {
        val read = CompletableDeferred<Unit>()
        val slow = object : SettingsRepository by settings {
            override suspend fun getSettings(): AppSettings {
                read.await()
                return settings.getSettings()
            }
        }
        val vm = viewModel(repository = slow)

        repeat(2) {
            vm.sendIntent(RideDetailUiIntent.SuggestAiSummary)
            runCurrent()
            assertTrue(vm.uiState.value.aiSummaryLoading)
        }
        read.complete(Unit)
        runCurrent()

        assertEquals(1, aiEngine.summarizeRideCalls)
    }

    private suspend fun TestScope.only(intent: RideDetailUiIntent): RideCommand {
        val viewModel = viewModel()
        viewModel.sendIntent(intent)
        runCurrent()
        return library.commands.single()
    }

    @Test
    fun theRideLoadsWithItsSceneAndCharts() = runTest {
        val state = viewModel().uiState.value

        assertNotNull(state.document)
        assertEquals(1, state.scene.segments.size)
        assertEquals(21, state.charts.distances.size)
    }

    @Test
    fun renamingSendsOnlyTheRename() = runTest {
        assertEquals(RideCommand.Rename("a", "Sur"), only(RideDetailUiIntent.Rename("Sur")))
    }

    @Test
    fun aBlankNameClearsTheTitle() = runTest {
        assertEquals(RideCommand.Rename("a", null), only(RideDetailUiIntent.Rename("  ")))
    }

    @Test
    fun notesFavouriteJoinAndSplitSendTheirCommandAndNothingElse() = runTest {
        assertEquals(RideCommand.SetNotes("a", "Lluvia"), only(RideDetailUiIntent.SetNotes("Lluvia")))
        library.commands.clear()
        assertEquals(RideCommand.SetFavorite("a", true), only(RideDetailUiIntent.ToggleFavorite))
        library.commands.clear()
        assertEquals(RideCommand.JoinWithPrevious("a"), only(RideDetailUiIntent.JoinWithPrevious))
        library.commands.clear()
        assertEquals(RideCommand.SplitSegment("a", "s-a"), only(RideDetailUiIntent.SplitSegment("s-a")))
    }

    @Test
    fun deletingSendsTheDeleteAndLeaves() = runTest {
        val viewModel = viewModel()
        viewModel.uiEvents.test {
            viewModel.sendIntent(RideDetailUiIntent.Delete)
            assertEquals(RideDetailUiEvent.NavigateBack, awaitItem())
        }
        assertEquals(listOf<RideCommand>(RideCommand.Delete("a")), library.commands)
        assertEquals(1, exportFiles.cleared)
    }

    @Test
    fun aFingerOnTheChartMovesTheCursorOnTheMap() = runTest {
        val viewModel = viewModel()
        val target = viewModel.uiState.value.charts.distances[10]

        viewModel.sendIntent(RideDetailUiIntent.MoveCursor(target))
        runCurrent()

        assertEquals(10, viewModel.uiState.value.cursor)
        assertTrue(viewModel.uiState.value.scene.markers.any { it.kind == com.opensab.app.ui.rides.map.SceneMarkerKind.CURSOR })
    }

    private fun TestScope.detailOf(ride: com.opensab.domain.ride.store.LoadedRide): RideDetailViewModel {
        val library = FakeRideLibrary(listOf(ride))
        val viewModel = RideDetailViewModel("a", library, settings, exportFiles, clock, aiEngine, autoCoordinator(library))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel
    }

    @Test
    fun theCursorStillPointsAtTheSameFix() = runTest {
        // The first fix after the pause says no speed, and does not take the one of the jump.
        val fixes = PausedRide.fixes.mapIndexed { i, fix -> if (i == 101) fix.copy(speedMps = null) else fix }
        val viewModel = detailOf(PausedRide.ride(fixes = fixes))

        viewModel.sendIntent(RideDetailUiIntent.TapMap(fixes[101].position))
        runCurrent()

        with(viewModel.uiState.value) {
            assertEquals(101, cursor)
            assertEquals(fixes[101].timeMillis, reading!!.timeMillis)
            assertEquals(1_000.0, reading!!.distanceMeters, 5.0)
            assertEquals(0.0, reading!!.speedMps!!, 0.0)
        }
    }

    @Test
    fun theRowOfASegmentLeavesItsPauseOut() = runTest {
        assertEquals(2_000.0, detailOf(PausedRide.ride()).uiState.value.segments.single().distanceMeters, 5.0)
    }

    @Test
    fun aSegmentThatOnlyMovedWhilePausedHasNoRow() = runTest {
        val still = PausedRide.fixes.filterIndexed { i, _ -> i in 99..102 }
        val pause = PausedRide.pause.copy(fixIndex = 2)

        assertEquals(emptyList<SegmentRow>(), detailOf(PausedRide.ride(fixes = still, events = listOf(pause))).uiState.value.segments)
    }

    /** Moving the finger only moves the cursor: the route is not rebuilt, so the map is not restyled. */
    @Test
    fun movingTheCursorKeepsTheSameRoute() = runTest {
        val viewModel = viewModel()
        val distances = viewModel.uiState.value.charts.distances
        viewModel.sendIntent(RideDetailUiIntent.MoveCursor(distances[5]))
        runCurrent()
        val before = viewModel.uiState.value.scene.segments

        viewModel.sendIntent(RideDetailUiIntent.MoveCursor(distances[10]))
        runCurrent()

        org.junit.Assert.assertSame(before, viewModel.uiState.value.scene.segments)
    }

    @Test
    fun colouringChangesTheScene() = runTest {
        val viewModel = viewModel()
        val bySpeed = viewModel.uiState.value.scene

        viewModel.sendIntent(RideDetailUiIntent.SetColoring(RideColoring.ALTITUDE))
        runCurrent()

        assertEquals(RideColoring.ALTITUDE, viewModel.uiState.value.coloring)
        assertTrue(bySpeed != viewModel.uiState.value.scene)
    }

    @Test
    fun openingInAnotherAppIsAViewOfTheGpx() = runTest {
        val viewModel = viewModel()
        viewModel.uiEvents.test {
            viewModel.sendIntent(RideDetailUiIntent.OpenIn)
            val event = awaitItem() as RideDetailUiEvent.Share
            assertEquals(ShareRide.Action.VIEW, event.action)
            assertEquals(RideExportFormat.GPX.mimeType, event.mime)
        }
    }

    @Test
    fun hidingTheStartAddsAPrivateZoneThereAndSendsNothingToTheStore() = runTest {
        val viewModel = viewModel()

        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = true))
        runCurrent()

        val zone = settings.getSettings().rides.privateZones.single()
        assertEquals(42.5, zone.latitude, 1e-9)
        assertEquals(-8.8, zone.longitude, 1e-9)
        assertEquals(300, zone.radiusMeters)
        assertEquals(emptyList<RideCommand>(), library.commands)
    }

    @Test
    fun hidingTheStartTwiceLeavesOneZoneAndTheSwitchReadsOn() = runTest {
        val viewModel = viewModel()

        repeat(2) { viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = true)); runCurrent() }

        assertEquals(1, settings.getSettings().rides.privateZones.size)
        assertEquals(true, viewModel.uiState.value.startHidden)
        assertEquals(false, viewModel.uiState.value.endHidden)
    }

    @Test
    fun showingTheStartAgainAsksFirstBecauseAZoneHidesThatPlaceOnEveryRide() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = true))
        runCurrent()

        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = false))
        runCurrent()

        assertEquals(1, settings.getSettings().rides.privateZones.size)
        assertEquals(ZoneRemoval(start = true, zones = 1, alsoOtherEnd = false), viewModel.uiState.value.zoneRemoval)
    }

    @Test
    fun confirmingTakesTheZonesAtThatEndAway() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = true))
        runCurrent()
        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = false))
        runCurrent()

        viewModel.sendIntent(RideDetailUiIntent.ConfirmZoneRemoval)
        runCurrent()

        assertEquals(emptyList<Any>(), settings.getSettings().rides.privateZones)
        assertEquals(false, viewModel.uiState.value.startHidden)
        assertNull(viewModel.uiState.value.zoneRemoval)
    }

    @Test
    fun dismissingTheQuestionKeepsTheZone() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = true))
        runCurrent()
        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = false))
        runCurrent()

        viewModel.sendIntent(RideDetailUiIntent.DismissZoneRemoval)
        runCurrent()

        assertEquals(1, settings.getSettings().rides.privateZones.size)
        assertEquals(true, viewModel.uiState.value.startHidden)
        assertNull(viewModel.uiState.value.zoneRemoval)
    }

    @Test
    fun aZoneOverBothEndsSaysThatTheOtherEndShowsToo() = runTest {
        settings.updateSettings { it.copy(rides = it.rides.copy(privateZones = listOf(PrivateZone(42.504, -8.797, 2_000)))) }
        val viewModel = viewModel()
        runCurrent()

        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = false, hidden = false))
        runCurrent()

        assertEquals(ZoneRemoval(start = false, zones = 1, alsoOtherEnd = true), viewModel.uiState.value.zoneRemoval)
    }

    @Test
    fun turningAnUncoveredEndOffAsksNothing() = runTest {
        val viewModel = viewModel()

        viewModel.sendIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = false))
        runCurrent()

        assertNull(viewModel.uiState.value.zoneRemoval)
    }

    @Test
    fun theTrimSwitchPutsTheDefaultTrimOnAndTakesItOff() = runTest {
        val viewModel = viewModel()

        viewModel.sendIntent(RideDetailUiIntent.SetTrim(true))
        runCurrent()
        assertEquals(200, settings.getSettings().rides.exportTrimMeters)
        assertEquals(200, viewModel.uiState.value.trimMeters)

        viewModel.sendIntent(RideDetailUiIntent.SetTrim(false))
        runCurrent()
        assertEquals(0, settings.getSettings().rides.exportTrimMeters)
    }

    @Test
    fun joiningIsOfferedOnlyWhenAnEarlierRideExists() = runTest {
        assertEquals(false, viewModel().uiState.value.canJoinPrevious)
    }

    @Test
    fun anEarlierRideMakesJoiningPossible() = runTest {
        val withEarlier = FakeRideLibrary(listOf(FakeRideLibrary.ride("a", 2, "Costa"), FakeRideLibrary.ride("b", 0, "Antes")))
        val viewModel = RideDetailViewModel("a", withEarlier, settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator(withEarlier))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(true, viewModel.uiState.value.canJoinPrevious)
    }

    @Test
    fun aSegmentOfOneFixIsNoRowAndAGapUnderAMinuteIsNotShown() = runTest {
        val base = FakeRideLibrary.ride("a", 0, "Costa")
        val lone = base.segments.single().let { segment ->
            LoadedSegment(SegmentDocument("s-lone", startMillis = FakeRideLibrary.START - 30_000, endMillis = FakeRideLibrary.START - 30_000, closeKind = CloseKind.SESSION_CLOSED), listOf(segment.fixes.first().copy(timeMillis = FakeRideLibrary.START - 30_000)), emptyList())
        }
        val ride = base.copy(document = base.document.copy(segmentIds = listOf("s-lone") + base.document.segmentIds), segments = listOf(lone) + base.segments)
        val viewModel = RideDetailViewModel("a", FakeRideLibrary(listOf(ride)), settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator())
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        val rows = viewModel.uiState.value.segments
        assertEquals(listOf("s-a"), rows.map { it.id })
        assertEquals(null, rows.single().gapBeforeMillis)
    }

    @Test
    fun aWeatherReadingRepeatedUnderAnotherPlaceNameIsShownOnce() = runTest {
        val base = FakeRideLibrary.ride("a", 0, "Costa")
        fun weather(at: Long, celsius: Double, place: String) = com.opensab.domain.ride.RideEvent.Weather(
            FakeRideLibrary.START + at, null, null, celsius, com.opensab.domain.weather.WeatherConditionType.CLOUDY,
            com.opensab.domain.weather.WmoCaption.OVERCAST, place,
        )
        val events = listOf(weather(0, 12.0, "Fisterra"), weather(1_000, 12.0, "Corcubión"), weather(2_000, 11.0, "Corcubión"))
        val ride = base.copy(segments = listOf(base.segments.single().copy(events = events)))
        val viewModel = RideDetailViewModel("a", FakeRideLibrary(listOf(ride)), settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator())
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(listOf(12.0, 11.0), viewModel.uiState.value.events.map { (it as com.opensab.domain.ride.RideEvent.Weather).celsius })
    }

    @Test
    fun aSegmentThatGoesNowhereIsNoRow() {
        runTest {
            val base = FakeRideLibrary.ride("a", 0, "Costa")
            val first = base.segments.single().fixes.first()
            val still = LoadedSegment(
                SegmentDocument("s-still", startMillis = FakeRideLibrary.START - 40_000, endMillis = FakeRideLibrary.START - 30_000, closeKind = CloseKind.SESSION_CLOSED),
                listOf(first.copy(timeMillis = FakeRideLibrary.START - 40_000), first.copy(timeMillis = FakeRideLibrary.START - 30_000)),
                emptyList(),
            )
            val ride = base.copy(document = base.document.copy(segmentIds = listOf("s-still") + base.document.segmentIds), segments = listOf(still) + base.segments)
            val viewModel = RideDetailViewModel("a", FakeRideLibrary(listOf(ride)), settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator())
            backgroundScope.launch { viewModel.uiState.collect {} }
            runCurrent()

            assertEquals(listOf("s-a"), viewModel.uiState.value.segments.map { it.id })
        }
    }

    @Test
    fun thePeekLineNamesTheBikeTheTemperatureAndTheStops() {
        val ride = FakeRideLibrary.ride("a").document
        val stop = com.opensab.domain.ride.metrics.Stop(com.opensab.domain.ride.metrics.StopKind.STOPPED, 42.5, -8.8, 0L, 180_000L)
        val summary = ride.summary!!.copy(
            stops = listOf(stop, stop),
            weather = com.opensab.domain.ride.RideWeather(12.4, 11.0, 13.0, com.opensab.domain.weather.WeatherConditionType.CLOUDY),
        )

        val parts = RideDetailUiState(document = ride.copy(summary = summary)).peekParts

        assertEquals(listOf(PeekPart.Vehicle("CB650R"), PeekPart.Temperature(12), PeekPart.Stops(2)), parts)
    }

    @Test
    fun aRideWithoutBikeOrWeatherShowsOnlyItsStops() {
        val ride = FakeRideLibrary.ride("a").document
        val stop = com.opensab.domain.ride.metrics.Stop(com.opensab.domain.ride.metrics.StopKind.STOPPED, 42.5, -8.8, 0L, 180_000L)

        val parts = RideDetailUiState(document = ride.copy(vehicleName = null, summary = ride.summary!!.copy(stops = listOf(stop)))).peekParts

        assertEquals(listOf(PeekPart.Stops(1)), parts)
    }

    @Test
    fun focusingAHighlightSwitchesColoringMovesCursorAndFramesThePoint() = runTest {
        val viewModel = viewModel()
        val highlight = RideHighlight(
            kind = HighlightKind.MAX_ALTITUDE,
            distanceMeters = viewModel.uiState.value.charts.distances.last(),
            position = com.opensab.domain.geo.LatLon(42.51, -8.81),
            value = 350.0,
        )

        viewModel.sendIntent(RideDetailUiIntent.FocusHighlight(highlight))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(RideColoring.ALTITUDE, state.coloring)
        assertNotNull(state.reading)
        assertEquals(highlight.position, state.focus?.position)
        val firstId = state.focus!!.id

        viewModel.sendIntent(RideDetailUiIntent.FocusHighlight(highlight))
        runCurrent()
        assertEquals(firstId + 1, viewModel.uiState.value.focus?.id)
        assertEquals(HighlightKind.MAX_ALTITUDE, viewModel.uiState.value.activeHighlight)

        viewModel.sendIntent(RideDetailUiIntent.MoveCursor(viewModel.uiState.value.charts.distances.first()))
        runCurrent()
        assertEquals(null, viewModel.uiState.value.activeHighlight)
    }

    private fun altitudePeak(viewModel: RideDetailViewModel) = RideHighlight(
        kind = HighlightKind.MAX_ALTITUDE,
        distanceMeters = viewModel.uiState.value.charts.distances.last(),
        position = com.opensab.domain.geo.LatLon(42.51, -8.81),
        value = 350.0,
    )

    @Test
    fun aConsumedFocusIsGoneSoComingBackToTheDetailNeverFramesItAgain() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RideDetailUiIntent.FocusHighlight(altitudePeak(viewModel)))
        runCurrent()
        val focus = viewModel.uiState.value.focus!!

        viewModel.sendIntent(RideDetailUiIntent.FocusConsumed(focus.id))
        runCurrent()

        assertEquals(null, viewModel.uiState.value.focus)
        assertEquals(HighlightKind.MAX_ALTITUDE, viewModel.uiState.value.activeHighlight)
    }

    @Test
    fun consumingAnOlderFocusLeavesTheNewerOneInPlace() = runTest {
        val viewModel = viewModel()
        viewModel.sendIntent(RideDetailUiIntent.FocusHighlight(altitudePeak(viewModel)))
        runCurrent()
        val older = viewModel.uiState.value.focus!!
        viewModel.sendIntent(RideDetailUiIntent.FocusHighlight(altitudePeak(viewModel)))
        runCurrent()

        viewModel.sendIntent(RideDetailUiIntent.FocusConsumed(older.id))
        runCurrent()

        assertEquals(older.id + 1, viewModel.uiState.value.focus?.id)
    }

    @Test
    fun tappingTheMapNearTheRouteSnapsTheCursorAndFarAwayTapsAreIgnored() = runTest {
        val viewModel = viewModel()
        val fixes = FakeRideLibrary.ride("a", 0, "Costa").segments.single().fixes
        val mid = fixes[10]

        // Far away (100 km north): ignored, cursor stays null.
        viewModel.sendIntent(RideDetailUiIntent.TapMap(com.opensab.domain.geo.LatLon(mid.latitude + 1.0, mid.longitude)))
        runCurrent()
        assertEquals(null, viewModel.uiState.value.cursor)

        // Right next to fix 10: snaps cursor to 10.
        viewModel.sendIntent(RideDetailUiIntent.TapMap(com.opensab.domain.geo.LatLon(mid.latitude + 0.0001, mid.longitude)))
        runCurrent()
        assertEquals(10, viewModel.uiState.value.cursor)
        assertNotNull(viewModel.uiState.value.reading)
    }

    @Test
    fun aLoneRideGetsNoRecordBadges() = runTest {
        assertEquals(emptyList<RideRecordBadge>(), viewModel().uiState.value.recordBadges)
    }

    @Test
    fun theWinningRideAmongMultipleRidesEarnsItsRecordBadges() = runTest {
        val baseA = FakeRideLibrary.ride("a", 0, "Longer")
        val baseB = FakeRideLibrary.ride("b", 1, "Shorter")
        val longA = baseA.copy(
            document = baseA.document.copy(
                summary = baseA.document.summary!!.copy(
                    distanceMeters = 120_000.0,
                    maxSpeedMps = 35.0,
                ),
            ),
        )
        val shortB = baseB.copy(
            document = baseB.document.copy(
                summary = baseB.document.summary!!.copy(
                    distanceMeters = 10_000.0,
                    maxSpeedMps = 18.0,
                ),
            ),
        )
        val multi = FakeRideLibrary(listOf(longA, shortB))
        val vmA = RideDetailViewModel("a", multi, settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator(multi))
        backgroundScope.launch { vmA.uiState.collect {} }
        runCurrent()

        assertTrue(RideRecordBadge.LONGEST in vmA.uiState.value.recordBadges)
        assertTrue(RideRecordBadge.FASTEST in vmA.uiState.value.recordBadges)

        val vmB = RideDetailViewModel("b", multi, settings, TempRideExportFiles(), clock, aiEngine, autoCoordinator(multi))
        backgroundScope.launch { vmB.uiState.collect {} }
        runCurrent()

        assertTrue(RideRecordBadge.LONGEST !in vmB.uiState.value.recordBadges)
        assertTrue(RideRecordBadge.FASTEST !in vmB.uiState.value.recordBadges)
    }
}
