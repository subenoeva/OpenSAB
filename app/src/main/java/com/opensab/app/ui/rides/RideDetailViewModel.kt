package com.opensab.app.ui.rides

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.rides.map.CameraFocus
import com.opensab.app.ui.rides.map.Lttb
import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.domain.ride.export.RideExportFormat
import com.opensab.domain.ride.export.RideExporter
import com.opensab.domain.ride.metrics.Distance
import com.opensab.domain.ride.metrics.TrackPieces
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ai.AiLimits
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.AutoRideSummaryCoordinator
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.ai.RideAiInput
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.PrivateZone
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.resolveRideTextLanguage
import com.opensab.logging.Log
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.util.Locale

@HiltViewModel(assistedFactory = RideDetailViewModel.Factory::class)
class RideDetailViewModel @AssistedInject constructor(
    @Assisted private val rideId: String,
    private val library: RideLibrary,
    private val settingsRepository: SettingsRepository,
    private val exportFiles: RideExportFiles,
    private val clock: Clock,
    private val localAiEngine: LocalAiEngine,
    private val autoRideSummaryCoordinator: AutoRideSummaryCoordinator,
) : BaseViewModel<RideDetailUiState, RideDetailUiIntent, RideDetailUiEvent>(RideDetailUiState(zone = clock.zone)) {

    @AssistedFactory
    interface Factory {
        fun create(rideId: String): RideDetailViewModel
    }

    private companion object {
        const val MIN_GAP_MILLIS = 60_000L
        const val MIN_SEGMENT_METERS = 50.0
    }

    private var loaded: LoadedRide? = null
    private var rides: RideSettings? = null
    private var focusSeq = 0L

    private fun ends(): Pair<Fix, Fix>? {
        val fixes = loaded?.segments?.filter { it.readable }?.flatMap { it.fixes }.orEmpty()
        return if (fixes.isEmpty()) null else fixes.first() to fixes.last()
    }

    private fun covered(zones: List<PrivateZone>, fix: Fix): Boolean =
        zones.any { GeoMath.haversineMeters(LatLon(it.latitude, it.longitude), fix.position) <= it.radiusMeters }

    /** The share sheet's switches and postcard read what the settings hold now, never what was last tapped. */
    private fun privacy() {
        val current = rides ?: return
        val zones = current.privateZones
        val (first, last) = ends() ?: return
        val recorded = loaded?.segments?.filter { it.readable && it.fixes.isNotEmpty() }?.map { it.track }.orEmpty()
        val postcard = RidePostcardBuilder.build(recorded, current.exportTrimMeters, zones)
        updateState { copy(startHidden = covered(zones, first), endHidden = covered(zones, last), postcard = postcard) }
    }

    /** The readable fixes and their speeds, worked out once per loaded ride instead of on every cursor move. */
    private var track: Pair<LoadedRide, Pair<List<Fix>, List<Double>>>? = null

    private fun trackOf(ride: LoadedRide): Pair<List<Fix>, List<Double>> {
        track?.takeIf { it.first === ride }?.let { return it.second }
        val flat = ride.pieces.flatMap { it.fixes }
        // By piece: the first fix after a pause has no speed of its own to take from the jump.
        return (flat to ride.pieces.flatMap { RideMapScenes.values(it.fixes, RideColoring.SPEED) }).also { track = ride to it }
    }

    init {
        viewModelScope.launch {
            library.rides.map { rides ->
                val document = rides.firstOrNull { it.id == rideId }
                val start = document?.summary?.startMillis
                val canJoin = start != null && rides.any { it.id != rideId && (it.summary?.startMillis ?: Long.MAX_VALUE) < start }
                val badges = if (rides.size < 2 || document == null) {
                    emptyList()
                } else {
                    val rec = RideStatsPresentation.records(rides)
                    buildList {
                        if (rec.longest?.rideId == rideId) add(RideRecordBadge.LONGEST)
                        if (rec.mostClimb?.rideId == rideId) add(RideRecordBadge.MOST_CLIMB)
                        if (rec.fastest?.rideId == rideId) add(RideRecordBadge.FASTEST)
                        if (rec.mostLean?.rideId == rideId) add(RideRecordBadge.MOST_LEAN)
                        if (rec.curviest?.rideId == rideId) add(RideRecordBadge.CURVIEST)
                    }
                }
                Triple(document, canJoin, badges)
            }.distinctUntilChanged().collect { (document, canJoinPrevious, badges) ->
                if (document == null) {
                    updateState { copy(loading = false, missing = true, canJoinPrevious = false, recordBadges = emptyList()) }
                    return@collect
                }
                // Publish the in-memory summary immediately on frame 0 so the sheet header and stats
                // appear without waiting for track.bin disk IO.
                updateState { copy(document = document, missing = false, canJoinPrevious = canJoinPrevious, recordBadges = badges) }
                val previous = loaded
                if (previous == null || previous.document.segmentIds != document.segmentIds) {
                    loaded = library.load(rideId)
                } else {
                    loaded = previous.copy(document = document)
                }
                rebuild()
                privacy()
            }
        }
        viewModelScope.launch {
            settingsRepository.settingsFlow.map { it.rides }.distinctUntilChanged().collect { latest ->
                rides = latest
                updateState { copy(unit = latest.distanceUnit, trimMeters = latest.exportTrimMeters) }
                privacy()
            }
        }
        viewModelScope.launch {
            combine(
                settingsRepository.settingsFlow.map { it.ai }.distinctUntilChanged(),
                localAiEngine.modelState,
            ) { ai, model ->
                ai.enabled && ai.rideSummaries &&
                    model !is AiModelState.NotInstalled &&
                    model !is AiModelState.UnsupportedDevice
            }.distinctUntilChanged().collect { available ->
                updateState { copy(aiSummaryAvailable = available) }
            }
        }
        viewModelScope.launch {
            autoRideSummaryCoordinator.generatingRideIds
                .map { rideId in it }
                .distinctUntilChanged()
                .collect { generating ->
                    updateState { copy(autoSummaryLoading = generating) }
                }
        }
    }

    /** Rides recorded before the recorder ignored place names carry the same reading twice. */
    private fun withoutRepeatedWeather(events: List<RideEvent>): List<RideEvent> {
        var last: RideEvent.Weather? = null
        return events.filter { event ->
            if (event !is RideEvent.Weather) return@filter true
            val repeated = last?.let { it.celsius == event.celsius && it.condition == event.condition } == true
            last = event
            !repeated
        }
    }

    private fun rebuild() {
        val ride = loaded ?: run {
            updateState { copy(loading = false, missing = true) }
            return
        }
        val readable = ride.segments.filter { it.readable && it.fixes.isNotEmpty() }
        val charts = RideCharts.of(ride.pieces)
        val highlights = RideHighlights.of(ride.pieces, maxSpeedMps = ride.document.summary?.maxSpeedMps)
        // A segment that goes nowhere (a session that ended where it began) is no row of its own,
        // and a gap under a minute is not worth a line.
        var previousEnd: Long? = null
        val rows = readable.mapNotNull { segment ->
            val meters = Distance.rideMeters(TrackPieces.of(listOf(segment.track)).map { it.fixes })
            if (meters < MIN_SEGMENT_METERS) return@mapNotNull null
            val start = segment.fixes.first().timeMillis
            val end = segment.fixes.last().timeMillis
            SegmentRow(
                id = segment.document?.id.orEmpty(),
                startMillis = start,
                endMillis = end,
                distanceMeters = meters,
                gapBeforeMillis = previousEnd?.let { start - it }?.takeIf { it >= MIN_GAP_MILLIS },
            ).also { previousEnd = end }
        }
        updateState {
            copy(
                loading = false,
                missing = false,
                unsupported = ride.document.unsupported || readable.size < ride.segments.size,
                document = ride.document,
                charts = charts,
                highlights = highlights,
                segments = rows,
                events = withoutRepeatedWeather(ride.segments.flatMap { it.events }.sortedBy { it.timeMillis }),
                scene = RideMapScenes.detail(ride, coloring, cursor, ride.document.summary?.stops.orEmpty()),
            )
        }
        updateCursor(currentState.cursor)
    }

    override suspend fun handleIntent(intent: RideDetailUiIntent) {
        when (intent) {
            is RideDetailUiIntent.SetColoring -> {
                updateState { copy(coloring = intent.coloring) }
                rebuild()
            }
            is RideDetailUiIntent.MoveCursor -> {
                // A finger on the chart sends dozens of these a second: one new state each, not two.
                if (currentState.activeHighlight != null) updateState { copy(activeHighlight = null) }
                updateCursor(intent.distanceMeters?.let { Lttb.indexAt(currentState.charts.distances, it) })
            }
            is RideDetailUiIntent.FocusHighlight -> {
                val targetColoring = when (intent.highlight.kind) {
                    HighlightKind.MAX_SPEED -> RideColoring.SPEED
                    HighlightKind.MAX_ALTITUDE -> RideColoring.ALTITUDE
                    HighlightKind.MAX_LEAN_LEFT, HighlightKind.MAX_LEAN_RIGHT -> RideColoring.LEAN
                }
                if (currentState.coloring != targetColoring) {
                    updateState { copy(coloring = targetColoring) }
                    rebuild()
                }
                updateCursor(Lttb.indexAt(currentState.charts.distances, intent.highlight.distanceMeters))
                updateState { copy(activeHighlight = intent.highlight.kind, focus = CameraFocus(++focusSeq, intent.highlight.position)) }
            }
            is RideDetailUiIntent.FocusConsumed -> updateState { if (focus?.id == intent.id) copy(focus = null) else this }
            is RideDetailUiIntent.TapMap -> {
                val ride = loaded ?: return
                val (flat, _) = trackOf(ride)
                if (flat.isEmpty()) return
                var bestIdx = -1
                var bestMeters = Double.MAX_VALUE
                flat.forEachIndexed { i, fix ->
                    val d = GeoMath.haversineMeters(fix.position, intent.position)
                    if (d < bestMeters) {
                        bestMeters = d
                        bestIdx = i
                    }
                }
                val routeMeters = currentState.charts.distances.lastOrNull() ?: 0.0
                val snapRadius = maxOf(250.0, routeMeters * 0.04)
                if (bestIdx >= 0 && bestMeters <= snapRadius) {
                    updateState { copy(activeHighlight = null) }
                    updateCursor(bestIdx)
                }
            }
            is RideDetailUiIntent.Rename -> library.submit(RideCommand.Rename(rideId, intent.title.trim().ifEmpty { null }))
            is RideDetailUiIntent.SetNotes -> library.submit(RideCommand.SetNotes(rideId, intent.notes))
            RideDetailUiIntent.ToggleFavorite ->
                library.submit(RideCommand.SetFavorite(rideId, !(currentState.document?.favorite ?: false)))
            is RideDetailUiIntent.Export -> export(intent.format, ShareRide.Action.SEND)
            RideDetailUiIntent.OpenIn -> export(RideExportFormat.GPX, ShareRide.Action.VIEW)
            RideDetailUiIntent.JoinWithPrevious -> library.submit(RideCommand.JoinWithPrevious(rideId))
            is RideDetailUiIntent.SplitSegment -> library.submit(RideCommand.SplitSegment(rideId, intent.segmentId))
            RideDetailUiIntent.Delete -> {
                library.submit(RideCommand.Delete(rideId))
                exportFiles.clear()
                sendEvent(RideDetailUiEvent.NavigateBack)
            }
            is RideDetailUiIntent.SetEndHidden -> {
                val (first, last) = ends() ?: return
                val fix = if (intent.start) first else last
                if (!intent.hidden) {
                    // A zone hides that place on every ride: taking it away waits for the rider's yes.
                    val covering = settingsRepository.getSettings().rides.privateZones.filter { covered(listOf(it), fix) }
                    if (covering.isEmpty()) return
                    val other = if (intent.start) last else first
                    updateState { copy(zoneRemoval = ZoneRemoval(intent.start, covering.size, covering.any { covered(listOf(it), other) })) }
                    return
                }
                settingsRepository.updateSettings {
                    val zones = it.rides.privateZones
                    val next = if (covered(zones, fix)) zones else zones + PrivateZone(fix.latitude, fix.longitude, RidePrivacy.ZONE_METERS)
                    it.copy(rides = it.rides.copy(privateZones = next))
                }
            }
            RideDetailUiIntent.ConfirmZoneRemoval -> {
                val removal = currentState.zoneRemoval ?: return
                updateState { copy(zoneRemoval = null) }
                val (first, last) = ends() ?: return
                val fix = if (removal.start) first else last
                settingsRepository.updateSettings {
                    it.copy(rides = it.rides.copy(privateZones = it.rides.privateZones.filterNot { zone -> covered(listOf(zone), fix) }))
                }
            }
            RideDetailUiIntent.DismissZoneRemoval -> updateState { copy(zoneRemoval = null) }
            is RideDetailUiIntent.SetTrim -> settingsRepository.updateSettings {
                it.copy(rides = it.rides.copy(exportTrimMeters = if (intent.on) RidePrivacy.DEFAULT_TRIM_METERS else 0))
            }
            RideDetailUiIntent.SuggestAiSummary -> suggestAiSummary()
            is RideDetailUiIntent.ApplyAiSummary -> {
                updateState { copy(aiSuggestion = null) }
                val cleanTitle = intent.title.trim().ifEmpty { null }
                if (cleanTitle != null) {
                    library.submit(RideCommand.Rename(rideId, cleanTitle))
                }
                if (intent.note.isNotBlank()) {
                    library.submit(RideCommand.SetNotes(rideId, intent.note.trim()))
                }
            }
            RideDetailUiIntent.DismissAiSummary -> updateState { copy(aiSuggestion = null) }
            RideDetailUiIntent.Back ->
                sendEvent(RideDetailUiEvent.NavigateBack)
        }
    }

    private fun suggestAiSummary() {
        val document = currentState.document ?: return
        val summary = document.summary ?: return
        if (currentState.isSummaryGenerating) return
        val hour = Instant.ofEpochMilli(summary.startMillis).atZone(clock.zone).hour
        val timeOfDay = when (hour) {
            in 6..11 -> RideAiInput.TimeOfDay.MORNING
            in 12..17 -> RideAiInput.TimeOfDay.AFTERNOON
            in 18..21 -> RideAiInput.TimeOfDay.EVENING
            else -> RideAiInput.TimeOfDay.NIGHT
        }
        val input = RideAiInput.from(summary, document.vehicleName, currentState.unit, timeOfDay)
        // Before the settings are read, so a second press does not ask for another one.
        updateState { copy(aiSummaryLoading = true) }
        viewModelScope.launch {
            val suggestion = withTimeoutOrNull(AiLimits.RIDE_SUMMARY_UI_TIMEOUT_MS) {
                val language = resolveRideTextLanguage(settingsRepository.getSettings()) { Locale.getDefault().language }
                localAiEngine.summarizeRide(input, language)
            }
            if (suggestion != null) {
                updateState { copy(aiSummaryLoading = false, aiSuggestion = suggestion) }
            } else {
                updateState { copy(aiSummaryLoading = false) }
                sendEvent(RideDetailUiEvent.AiSummaryFailed)
            }
        }
    }

    private val coloring: RideColoring get() = currentState.coloring
    private val cursor: Int? get() = currentState.cursor

    private fun updateCursor(index: Int?) {
        val ride = loaded ?: return
        val (flat, speeds) = trackOf(ride)
        val fix = index?.let(flat::getOrNull)
        updateState {
            copy(
                cursor = fix?.let { index },
                reading = if (fix != null) {
                    CursorReading(fix.timeMillis, charts.distances.getOrElse(index) { 0.0 }, speeds.getOrNull(index), fix.altitudeMeters)
                } else {
                    null
                },
                scene = RideMapScenes.withCursor(scene, fix?.position),
            )
        }
    }

    private suspend fun export(format: RideExportFormat, action: ShareRide.Action) {
        val ride = loaded ?: return
        val settings = settingsRepository.getSettings().rides
        val zone = clock.zone
        try {
            val file = withContext(Dispatchers.IO) {
                exportFiles.file(RideExporter.fileName(ride, format.extension, settings, zone)).apply {
                    writeText(RideExporter.write(ride, format, settings, zone))
                }
            }
            Log.i("Exported a ride as %s", format)
            sendEvent(RideDetailUiEvent.Share(file, format.mimeType, action))
        } catch (failure: IOException) {
            Log.e(failure, "Ride export failed")
            sendEvent(RideDetailUiEvent.ExportFailed)
        }
    }
}
