package com.opensab.app.ui.rides

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Edit
import com.opensab.domain.settings.RideMapLayer
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Architecture
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.opensab.app.ui.rides.map.MapFraming
import com.opensab.app.ui.rides.map.MapSnapshotter
import com.opensab.app.ui.rides.sheet.rememberRideSheetState
import com.opensab.app.ui.rides.sheet.SheetStops
import com.opensab.app.ui.rides.sheet.SheetStop
import com.opensab.app.ui.rides.sheet.RideSheet
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Brush
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import com.opensab.app.ui.rides.map.RideRamp
import com.opensab.domain.settings.RideDistanceUnit
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.rides.map.ChartPoint
import com.opensab.app.ui.rides.map.MapBackdrop
import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMap
import com.opensab.app.ui.rides.map.SceneMarkerKind
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.export.RideExportFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.draw.drawWithCache
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.common.DropdownMenu
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.RideSummary
import java.time.ZoneId
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideDetailScreen(
    state: RideDetailUiState,
    backdrop: MapBackdrop,
    onIntent: (RideDetailUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    onPickLayer: ((RideMapLayer) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenAiSettings: (() -> Unit)? = null,
) {
    val locale = LocalLocale.current.platformLocale
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<DetailDialog?>(null) }
    var share by remember { mutableStateOf(false) }
    var postcard by remember { mutableStateOf(false) }
    val document = state.document
    val title = remember(document?.title, document?.summary?.startMillis, state.zone, locale) {
        document?.let { it.title?.takeIf(String::isNotBlank) ?: dateTime(it.summary?.startMillis ?: 0L, state.zone, locale) }.orEmpty()
    }

    @Composable
    fun Actions() {
        if (document == null) return
        IconButton(onClick = { onIntent(RideDetailUiIntent.ToggleFavorite) }) {
            Icon(
                if (document.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = stringResource(R.string.rides_cd_favorite),
                tint = if (document.favorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.rides_cd_more))
            }
            DetailMenu(
                expanded = menu,
                canJoinPrevious = state.canJoinPrevious,
                aiSummaryAvailable = state.aiSummaryAvailable,
                aiSummaryLoading = state.isSummaryGenerating,
                onOpenSettings = onOpenSettings,
                onOpenAiSettings = onOpenAiSettings,
                onDismiss = { menu = false },
                onDialog = { dialog = it },
                onIntent = onIntent,
            )
        }
    }

    /** At the sheet's top the header right below already carries the title and the favourite. */
    @Composable
    fun Bar(compact: Boolean = false, showTitle: Boolean = !compact, onCollapse: () -> Unit = {}) {
        TopAppBar(
            navigationIcon = {
                // At the sheet's top the arrow lowers the sheet, as system back does.
                if (compact) {
                    IconButton(onClick = onCollapse) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.rides_sheet_collapse))
                    }
                } else {
                    IconButton(onClick = { onIntent(RideDetailUiIntent.Back) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.rides_cd_back))
                    }
                }
            },
            title = {
                AnimatedVisibility(
                    visible = showTitle,
                    enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 },
                    exit = fadeOut(tween(120)),
                ) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            actions = {
                if (compact) {
                    IconButton(onClick = { share = true }) {
                        Icon(Icons.Default.Share, contentDescription = stringResource(R.string.rides_cd_share))
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.rides_cd_more))
                        }
                        DetailMenu(
                            expanded = menu,
                            canJoinPrevious = state.canJoinPrevious,
                            aiSummaryAvailable = state.aiSummaryAvailable,
                            aiSummaryLoading = state.isSummaryGenerating,
                            onOpenSettings = onOpenSettings,
                            onOpenAiSettings = onOpenAiSettings,
                            onDismiss = { menu = false },
                            onDialog = { dialog = it },
                            onIntent = onIntent,
                        )
                    }
                } else {
                    Actions()
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }

    if (state.missing || document == null) {
        Scaffold(modifier = modifier, topBar = { Bar() }) { padding ->
            if (state.missing) Message(stringResource(R.string.rides_detail_missing), Modifier.padding(padding))
        }
        return
    }

    // The map behind, the sheet over it: one screen for the ride and its map.
    val sheet = rememberRideSheetState()
    val scope = rememberCoroutineScope()
    BackHandler(enabled = SheetStops.backHandled(sheet.stop, sheet.target)) { scope.launch { sheet.animateTo(SheetStop.PEEK) } }
    val density = LocalDensity.current
    val topMarginPx = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + FLOATING_BAR).roundToPx() }
    // The height the sheet rests at re-frames the route; while it is dragged, the map only slides its padding along.
    var restingSheetPx by remember { mutableStateOf<Int?>(null) }
    var replayPointIndex by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.settledHeightPx }.filterNotNull().distinctUntilChanged().collect { restingSheetPx = it }
    }

    var snapshotter by remember { mutableStateOf<MapSnapshotter?>(null) }
    var mapSnapshot by remember { mutableStateOf<ImageBitmap?>(null) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val heightPx = constraints.maxHeight
        val haptic = LocalHapticFeedback.current
        var pendingTapHaptic by remember { mutableStateOf(false) }
        LaunchedEffect(state.cursor) {
            if (pendingTapHaptic) {
                pendingTapHaptic = false
                if (state.cursor != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        val leanLeftPattern = stringResource(R.string.rides_highlight_lean_left)
        val leanRightPattern = stringResource(R.string.rides_highlight_lean_right)
        val annotations = remember(state.highlights, state.coloring, document.summary?.stops, state.unit, locale, leanLeftPattern, leanRightPattern) {
            RideMapAnnotations.build(
                highlights = state.highlights,
                coloring = state.coloring,
                stops = document.summary?.stops.orEmpty(),
                formatPeak = { h ->
                    when (h.kind) {
                        HighlightKind.MAX_SPEED -> RideFormat.speed(h.value, state.unit, locale)
                        HighlightKind.MAX_ALTITUDE -> RideFormat.meters(h.value, locale)
                        HighlightKind.MAX_LEAN_LEFT -> String.format(locale, leanLeftPattern, h.value.roundToInt())
                        HighlightKind.MAX_LEAN_RIGHT -> String.format(locale, leanRightPattern, h.value.roundToInt())
                    }
                },
                formatStop = { millis -> RideFormat.duration(millis) },
            )
        }
        val visibleAnnotations = remember(annotations, state.reading) {
            if (state.reading != null) emptyList() else annotations
        }
        val mapScene = remember(state.scene, visibleAnnotations) { state.scene.copy(annotations = visibleAnnotations) }
        val reading = state.reading
        val unit = state.unit
        val zone = state.zone
        val charts = state.charts
        val cursorPosition = remember(state.scene.markers) {
            state.scene.markers.firstOrNull { it.kind == SceneMarkerKind.CURSOR }?.position
        }
        var preReplayStop by remember { mutableStateOf<SheetStop?>(null) }
        RideMap(
            scene = mapScene,
            backdrop = backdrop,
            modifier = Modifier.fillMaxSize(),
            onTap = { tap ->
                pendingTapHaptic = true
                onIntent(RideDetailUiIntent.TapMap(tap.position))
            },
            framing = MapFraming(topPx = topMarginPx, bottomPx = restingSheetPx ?: 0, settled = restingSheetPx != null),
            controlsBottomPx = { sheet.visibleHeightPx },
            focus = state.focus,
            onFocusConsumed = { onIntent(RideDetailUiIntent.FocusConsumed(it)) },
            onReplayActiveChange = { active ->
                if (active) {
                    preReplayStop = sheet.target
                    scope.launch { sheet.animateTo(SheetStop.PEEK) }
                } else {
                    val restore = preReplayStop
                    preReplayStop = null
                    if (restore != null && restore != SheetStop.PEEK) {
                        scope.launch { sheet.animateTo(restore) }
                    }
                }
            },
            onPickLayer = onPickLayer,
            calloutPosition = cursorPosition,
            callout = {
                reading?.let { reading ->
                    CursorCallout(reading, unit, zone, locale) { onIntent(RideDetailUiIntent.MoveCursor(null)) }
                }
            },
            replayHud = { idx -> ReplayTelemetryHud(idx, charts, unit, locale) },
            onReplayPointChange = { replayPointIndex = it },
            onSnapshotterReady = { snapshotter = it },
        )
        AnimatedVisibility(
            visible = sheet.target != SheetStop.FULL,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(120)),
        ) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(onClick = { onIntent(RideDetailUiIntent.Back) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.rides_cd_back))
                }
                Spacer(Modifier.weight(1f))
                // Sharing is the action a rider looks for: in sight, not in the menu.
                FilledTonalIconButton(onClick = { share = true }) {
                    Icon(Icons.Default.Share, contentDescription = stringResource(R.string.rides_cd_share))
                }
                Spacer(Modifier.width(8.dp))
                Box {
                    FilledTonalIconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.rides_cd_more))
                    }
                    DetailMenu(
                        expanded = menu,
                        canJoinPrevious = state.canJoinPrevious,
                        aiSummaryAvailable = state.aiSummaryAvailable,
                        onOpenSettings = onOpenSettings,
                        onOpenAiSettings = onOpenAiSettings,
                        onDismiss = { menu = false },
                        onDialog = { dialog = it },
                        onIntent = onIntent,
                    )
                }
            }
        }
        // Fallback fixed card only for OwnTrace (MapLibre anchors the callout directly over the point).
        if (backdrop == MapBackdrop.OwnTrace) {
            val lastReading = rememberLast(state.reading)
            AnimatedVisibility(
                visible = state.reading != null,
                enter = fadeIn(tween(160)) + slideInVertically(tween(160)) { -it / 2 },
                exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 2 },
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(top = 68.dp, start = 16.dp, end = 68.dp),
            ) {
                lastReading?.let { reading ->
                    CursorCard(reading, state.unit, state.zone, locale, { onIntent(RideDetailUiIntent.MoveCursor(null)) }, Modifier)
                }
            }
        }
        RideSheet(
            state = sheet,
            header = {
                SheetHeader(
                    document = document,
                    recordBadges = state.recordBadges,
                    unit = state.unit,
                    title = title,
                    locale = locale,
                    aiSummaryAvailable = state.aiSummaryAvailable,
                    aiSummaryLoading = state.isSummaryGenerating,
                    onIntent = onIntent,
                    onOpenAiSettings = onOpenAiSettings,
                    onRename = { dialog = DetailDialog.RENAME },
                )
            },
            // The title comes up into the bar once the header has folded away under it.
            topBar = { Box(Modifier.statusBarsPadding()) { Bar(compact = true, showTitle = sheet.headerHidden) { scope.launch { sheet.animateTo(SheetStop.PEEK) } } } },
            half = { MetricBlock(state, locale, onIntent, replayDistanceMeters = replayPointIndex?.let(state.charts.distances::getOrNull)) },
        ) {
            detailItems(
                state = state,
                locale = locale,
                onIntent = onIntent,
                onEditNotes = { dialog = DetailDialog.NOTES },
                onOpenAiSettings = onOpenAiSettings,
                onFocusHighlight = { highlight ->
                    onIntent(RideDetailUiIntent.FocusHighlight(highlight))
                    if (sheet.target == SheetStop.FULL) scope.launch { sheet.animateTo(SheetStop.HALF) }
                },
            )
        }
    }

    if (share) {
        RideShareSheet(
            state = state,
            onIntent = onIntent,
            onOpenPostcard = {
                val canUseMap = state.trimMeters == 0 && !state.startHidden && !state.endHidden
                val cap = if (canUseMap) snapshotter else null
                if (cap != null) {
                    cap.capture { bmp ->
                        mapSnapshot = bmp?.asImageBitmap()
                        postcard = true
                    }
                } else {
                    mapSnapshot = null
                    postcard = true
                }
            },
            onDismiss = { share = false },
        )
    }
    if (postcard) {
        val context = androidx.compose.ui.platform.LocalContext.current
        RidePostcardDialog(
            title = title,
            dateLine = dateTime(document.summary?.startMillis ?: 0L, state.zone, locale),
            state = state,
            locale = locale,
            onDismiss = {
                postcard = false
                mapSnapshot = null
            },
            onShareError = {
                android.widget.Toast.makeText(context, R.string.rides_export_failed, android.widget.Toast.LENGTH_SHORT).show()
            },
            mapSnapshot = mapSnapshot,
        )
    }

    state.zoneRemoval?.let { removal ->
        AlertDialog(
            onDismissRequest = { onIntent(RideDetailUiIntent.DismissZoneRemoval) },
            destructive = true,
            title = { Text(stringResource(R.string.rides_zone_remove_title)) },
            text = {
                val body = pluralStringResource(R.plurals.rides_zone_remove_body, removal.zones, removal.zones)
                Text(if (removal.alsoOtherEnd) body + " " + stringResource(R.string.rides_zone_remove_other_end) else body)
            },
            confirmButton = {
                TextButton(onClick = { onIntent(RideDetailUiIntent.ConfirmZoneRemoval) }) {
                    Text(stringResource(R.string.rides_zone_remove_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { onIntent(RideDetailUiIntent.DismissZoneRemoval) }) {
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            },
        )
    }

    when (val open = dialog) {
        null -> Unit
        DetailDialog.RENAME -> TextDialog(
            title = stringResource(R.string.rides_rename_title),
            initial = document.title.orEmpty(),
            singleLine = true,
            onDismiss = { dialog = null },
            onSave = { onIntent(RideDetailUiIntent.Rename(it)); dialog = null },
        )
        DetailDialog.NOTES -> TextDialog(
            title = stringResource(R.string.rides_detail_notes),
            initial = document.notes.orEmpty(),
            singleLine = false,
            onDismiss = { dialog = null },
            onSave = { onIntent(RideDetailUiIntent.SetNotes(it)); dialog = null },
        )
        DetailDialog.DELETE -> AlertDialog(
            onDismissRequest = { dialog = null },
            destructive = true,
            title = { Text(stringResource(R.string.rides_delete_single_title)) },
            text = { Text(stringResource(R.string.rides_delete_body)) },
            confirmButton = {
                TextButton(onClick = { dialog = null; onIntent(RideDetailUiIntent.Delete) }) {
                    Text(stringResource(R.string.rides_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.dialog_action_cancel)) } },
        )
    }

    state.aiSuggestion?.let { suggestion ->
        var editedTitle by remember(suggestion) { mutableStateOf(suggestion.title) }
        var editedNote by remember(suggestion) { mutableStateOf(suggestion.note) }
        AlertDialog(
            onDismissRequest = { onIntent(RideDetailUiIntent.DismissAiSummary) },
            title = { Text(stringResource(R.string.rides_ai_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editedTitle,
                        onValueChange = { editedTitle = it },
                        label = { Text(stringResource(R.string.rides_ai_dialog_title_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editedNote,
                        onValueChange = { editedNote = it },
                        label = { Text(stringResource(R.string.rides_ai_dialog_note_label)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { onIntent(RideDetailUiIntent.SuggestAiSummary) },
                        enabled = !state.aiSummaryLoading,
                    ) {
                        Text(stringResource(R.string.rides_ai_dialog_regenerate))
                    }
                    TextButton(onClick = { onIntent(RideDetailUiIntent.ApplyAiSummary(editedTitle, editedNote)) }) {
                        Text(stringResource(R.string.rides_ai_dialog_apply))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { onIntent(RideDetailUiIntent.DismissAiSummary) }) {
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            },
        )
    }
}

private val FLOATING_BAR = 64.dp

/** What the sheet shows at its peek: the title, the line under it and the three numbers that matter most. */
@Composable
private fun SheetHeader(
    document: RideDocument,
    recordBadges: List<RideRecordBadge>,
    unit: RideDistanceUnit,
    title: String,
    locale: Locale,
    aiSummaryAvailable: Boolean = false,
    aiSummaryLoading: Boolean = false,
    onIntent: (RideDetailUiIntent) -> Unit,
    onOpenAiSettings: (() -> Unit)? = null,
    onRename: () -> Unit = {},
) {
    val summary = document.summary
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable(onClick = onRename),
            )
            if ((document.notes.isBlank() || aiSummaryLoading) && (aiSummaryAvailable || onOpenAiSettings != null)) {
                IconButton(
                    onClick = {
                        if (aiSummaryAvailable) {
                            onIntent(RideDetailUiIntent.SuggestAiSummary)
                        } else {
                            onOpenAiSettings?.invoke()
                        }
                    },
                    enabled = !aiSummaryLoading,
                ) {
                    if (aiSummaryLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = stringResource(
                                if (aiSummaryAvailable) R.string.rides_ai_suggest_button else R.string.rides_ai_setup_button
                            ),
                            tint = if (aiSummaryAvailable) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            },
                        )
                    }
                }
            }
            IconButton(onClick = { onIntent(RideDetailUiIntent.ToggleFavorite) }) {
                Icon(
                    if (document.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = stringResource(R.string.rides_cd_favorite),
                    tint = if (document.favorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val line = document.peekParts().map { part ->
            when (part) {
                is PeekPart.Vehicle -> Icons.Default.TwoWheeler to part.name
                is PeekPart.Temperature -> Icons.Default.Thermostat to "${part.celsius} °C"
                is PeekPart.Stops -> Icons.Default.PauseCircle to pluralStringResource(R.plurals.rides_stops_count, part.count, part.count)
            }
        }
        if (line.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                for ((icon, text) in line) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
        if (recordBadges.isNotEmpty()) {
            RecordBadgesRow(recordBadges, Modifier.padding(top = 8.dp, end = 8.dp))
        }
        if (summary != null) {
            Spacer(Modifier.height(14.dp))
            val heroItems = buildList {
                add(R.string.rides_detail_distance to RideFormat.distance(summary.distanceMeters, unit, locale))
                add(R.string.rides_detail_duration to RideFormat.duration(summary.durationMillis))
                summary.averageMovingSpeedMps?.let { add(R.string.rides_detail_average to RideFormat.speed(it, unit, locale)) }
            }
            Row(
                Modifier.fillMaxWidth().padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                heroItems.forEachIndexed { index, (label, value) ->
                    if (index > 0) {
                        VerticalDivider(
                            modifier = Modifier.height(34.dp).padding(horizontal = 4.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    HeadlineMetric(label, value, Modifier.weight(1f).padding(horizontal = 6.dp))
                }
            }
        }
    }
}

/** Subtle personal-record pills shown only when the rider has at least two rides. */
@Composable
private fun RecordBadgesRow(badges: List<RideRecordBadge>, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.tertiary
    val labelColor = MaterialTheme.colorScheme.tertiary
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (badge in badges) {
            val labelRes = when (badge) {
                RideRecordBadge.LONGEST -> R.string.rides_record_longest
                RideRecordBadge.MOST_CLIMB -> R.string.rides_record_most_climb
                RideRecordBadge.FASTEST -> R.string.rides_record_fastest
                RideRecordBadge.MOST_LEAN -> R.string.rides_record_most_lean
                RideRecordBadge.CURVIEST -> R.string.rides_record_curviest
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = accent.copy(alpha = 0.13f),
                border = BorderStroke(0.5.dp, accent.copy(alpha = 0.32f)),
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Default.EmojiEvents, contentDescription = null, tint = accent, modifier = Modifier.size(13.dp))
                    Text(
                        stringResource(labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeadlineMetric(label: Int, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(
            styledMetricValue(value, MaterialTheme.colorScheme.onSurfaceVariant),
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Keeps numeric runs ("74,6", "1", "46") bold and prominent while receding unit runs ("km", "h", "min", "km/h"). */
private fun styledMetricValue(raw: String, unitColor: Color) = buildAnnotatedString {
    val unitStyle = SpanStyle(
        color = unitColor,
        fontWeight = FontWeight.Medium,
        fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp),
    )
    var i = 0
    while (i < raw.length) {
        val isNum = raw[i].isDigit() || raw[i] == ',' || raw[i] == '.' || raw[i] == '+' || raw[i] == '-' || raw[i] == '−' || raw[i] == '°'
        val start = i
        while (i < raw.length) {
            val c = raw[i]
            val cNum = c.isDigit() || c == ',' || c == '.' || c == '+' || c == '-' || c == '−' || c == '°'
            if (cNum != isNum) break
            i++
        }
        val chunk = raw.substring(start, i)
        if (isNum) append(chunk) else withStyle(unitStyle) { append(chunk) }
    }
}

/** Live telemetry pill floating above the replay controls bar as the camera follows the route. */
@Composable
private fun ReplayTelemetryHud(pointIndex: Int, charts: RideCharts, unit: RideDistanceUnit, locale: Locale) {
    val distanceMeters = charts.distances.getOrNull(pointIndex) ?: return
    val speed = charts.speed.takeIf { it.size >= 2 }?.let { RideFormat.speed(ChartAxis.valueAt(it, distanceMeters), unit, locale) }
    val altitude = charts.altitude.takeIf { it.size >= 2 }?.let { RideFormat.meters(ChartAxis.valueAt(it, distanceMeters), locale) }
    val lean = charts.lean.takeIf { it.size >= 2 }?.let { ChartAxis.valueAt(it, distanceMeters).roundToInt() }?.takeIf { it >= 2 }?.let { "$it°" }
    val parts = listOfNotNull(
        RideFormat.distance(distanceMeters, unit, locale),
        speed,
        altitude,
        lean,
    )
    if (parts.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Text(
            parts.joinToString("  ·  "),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            maxLines = 1,
        )
    }
}

/** Point-anchored callout floating directly above the active cursor dot on MapLibre. */
@Composable
private fun CursorCallout(reading: CursorReading, unit: RideDistanceUnit, zone: ZoneId, locale: Locale, onClose: () -> Unit) {
    val fill = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
    val border = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, border),
            colors = CardDefaults.cardColors(containerColor = fill),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.padding(start = 12.dp, top = 7.dp, bottom = 7.dp)) {
                    Text(
                        time(reading.timeMillis, zone, locale),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        listOfNotNull(
                            RideFormat.distance(reading.distanceMeters, unit, locale),
                            reading.speedMps?.let { RideFormat.speed(it, unit, locale) },
                            reading.altitudeMeters?.let { RideFormat.meters(it, locale) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.rides_cd_clear_cursor),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Canvas(Modifier.size(width = 12.dp, height = 6.dp)) {
            val pointer = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width / 2f, size.height)
                close()
            }
            drawPath(pointer, fill)
            drawLine(border, Offset(0f, 0f), Offset(size.width / 2f, size.height), strokeWidth = 1.dp.toPx())
            drawLine(border, Offset(size.width, 0f), Offset(size.width / 2f, size.height), strokeWidth = 1.dp.toPx())
        }
    }
}

/** What is under the chart cursor, over the map. */
@Composable
private fun CursorCard(reading: CursorReading, unit: RideDistanceUnit, zone: ZoneId, locale: Locale, onClose: () -> Unit, modifier: Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(time(reading.timeMillis, zone, locale), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    listOfNotNull(
                        RideFormat.distance(reading.distanceMeters, unit, locale),
                        reading.speedMps?.let { RideFormat.speed(it, unit, locale) },
                        reading.altitudeMeters?.let { RideFormat.meters(it, locale) },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            // The cursor stays when the finger lifts; this is how it goes.
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.rides_cd_clear_cursor))
            }
        }
    }
}

private enum class DetailDialog { RENAME, NOTES, DELETE }

@Composable
private fun DetailMenu(
    expanded: Boolean,
    canJoinPrevious: Boolean,
    aiSummaryAvailable: Boolean,
    aiSummaryLoading: Boolean = false,
    onOpenSettings: (() -> Unit)?,
    onOpenAiSettings: (() -> Unit)?,
    onDismiss: () -> Unit,
    onDialog: (DetailDialog) -> Unit,
    onIntent: (RideDetailUiIntent) -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        fun item(label: Int, icon: ImageVector, action: () -> Unit): @Composable () -> Unit = {
            DropdownMenuItem(
                text = { Text(stringResource(label)) },
                leadingIcon = { Icon(icon, contentDescription = null) },
                onClick = { onDismiss(); action() },
            )
        }
        // Only looking after the ride here: sharing has its own sheet.
        item(R.string.rides_action_rename, Icons.Default.Edit) { onDialog(DetailDialog.RENAME) }()
        item(R.string.rides_action_notes, Icons.AutoMirrored.Filled.Notes) { onDialog(DetailDialog.NOTES) }()
        if (aiSummaryAvailable) {
            DropdownMenuItem(
                text = { Text(stringResource(if (aiSummaryLoading) R.string.rides_ai_suggest_loading else R.string.rides_ai_suggest_button)) },
                leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                enabled = !aiSummaryLoading,
                onClick = { onDismiss(); onIntent(RideDetailUiIntent.SuggestAiSummary) },
            )
        } else if (onOpenAiSettings != null) {
            val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rides_ai_suggest_button)) },
                leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                colors = MenuDefaults.itemColors(textColor = muted, leadingIconColor = muted),
                onClick = { onDismiss(); onOpenAiSettings() },
            )
        }
        if (canJoinPrevious) item(R.string.rides_action_join, Icons.AutoMirrored.Filled.MergeType) { onIntent(RideDetailUiIntent.JoinWithPrevious) }()
        if (onOpenSettings != null) item(R.string.settings_rides_title, Icons.Default.Settings, onOpenSettings)()
        HorizontalDivider()
        val danger = MaterialTheme.colorScheme.error
        DropdownMenuItem(
            text = { Text(stringResource(R.string.rides_action_delete)) },
            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
            colors = MenuDefaults.itemColors(textColor = danger, leadingIconColor = danger),
            onClick = { onDismiss(); onDialog(DetailDialog.DELETE) },
        )
    }
}

/** Shared 20 dp container matching [RidesScreen] and [SettingsScreen] across every detail block. */
@Composable
private fun DetailCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    OpenSabCard(
        modifier = modifier.padding(horizontal = 16.dp),
        onClick = onClick,
        content = content,
    )
}

/** Everything under the header: summary, colouring, stats, charts, segments, splits, events. */
private fun LazyListScope.detailItems(
    state: RideDetailUiState,
    locale: Locale,
    onIntent: (RideDetailUiIntent) -> Unit,
    onEditNotes: () -> Unit = {},
    onOpenAiSettings: (() -> Unit)? = null,
    onFocusHighlight: (RideHighlight) -> Unit = {},
) {
    val summary = state.document?.summary
    val highlightsByKind = state.highlights.associateBy { it.kind }
    if (state.unsupported) {
        item(key = "unsupported") { Message(stringResource(R.string.rides_detail_unsupported), Modifier) }
    }
    item(key = "ride-summary") {
        RideSummaryCard(
            summaryText = state.document?.notes?.takeIf(String::isNotBlank),
            aiSummaryAvailable = state.aiSummaryAvailable,
            isGenerating = state.isSummaryGenerating,
            onEdit = onEditNotes,
            onGenerate = { onIntent(RideDetailUiIntent.SuggestAiSummary) },
            onOpenAiSettings = onOpenAiSettings,
        )
    }
    if (summary != null) {
        item(key = "grid") {
            StatsGrid(
                summary = summary,
                unit = state.unit,
                locale = locale,
                onFocusMaxSpeed = highlightsByKind[HighlightKind.MAX_SPEED]?.let { h -> { onFocusHighlight(h) } },
                onFocusMaxAltitude = highlightsByKind[HighlightKind.MAX_ALTITUDE]?.let { h -> { onFocusHighlight(h) } },
            )
        }
        if (summary.maxLeanLeftDegrees != null || summary.maxLeanRightDegrees != null) {
            item(key = "lean-dial") {
                LeanDialCard(
                    leftDegrees = summary.maxLeanLeftDegrees,
                    rightDegrees = summary.maxLeanRightDegrees,
                    onFocusLeft = highlightsByKind[HighlightKind.MAX_LEAN_LEFT]?.let { h -> { onFocusHighlight(h) } },
                    onFocusRight = highlightsByKind[HighlightKind.MAX_LEAN_RIGHT]?.let { h -> { onFocusHighlight(h) } },
                )
            }
        }
    }
    summary?.weather?.let { weather ->
        item(key = "weather") {
            Section(stringResource(R.string.rides_detail_weather), Icons.Default.Thermostat) {
                Text(
                    stringResource(
                        R.string.rides_detail_weather_value,
                        weather.startCelsius.roundToInt(),
                        weather.minCelsius.roundToInt(),
                        weather.maxCelsius.roundToInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    if (state.segments.size > 1) {
        val segments = state.segments
        val unit = state.unit
        val zone = state.zone
        item(key = "segments") { SegmentsSection(segments, unit, zone, locale, onIntent) }
    }
    if (summary != null && summary.splits.isNotEmpty()) {
        val unit = state.unit
        item(key = "splits") {
            val rows = remember(summary) { SplitRows.of(summary) }
            Splits(rows, unit, locale)
        }
    }
    if (state.events.any { it !is RideEvent.SamplingChanged }) {
        val events = state.events
        val zone = state.zone
        item(key = "events") { EventsSection(events, zone, locale) }
    }
}

/**
 * Unified ride summary card: displays the auto-generated or rider-edited summary with discrete
 * edit/regenerate actions, live inline progress while generating, or a clean two-action empty
 * state when no summary exists yet.
 */
@Composable
private fun RideSummaryCard(
    summaryText: String?,
    aiSummaryAvailable: Boolean,
    isGenerating: Boolean,
    onEdit: () -> Unit,
    onGenerate: () -> Unit,
    onOpenAiSettings: (() -> Unit)?,
) {
    DetailCard(onClick = if (summaryText != null && !isGenerating) onEdit else null) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (aiSummaryAvailable || isGenerating) Icons.Default.AutoAwesome else Icons.AutoMirrored.Filled.Notes,
                    contentDescription = null,
                    tint = if (aiSummaryAvailable || isGenerating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.rides_detail_notes),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (summaryText != null && !isGenerating) {
                    if (aiSummaryAvailable) {
                        IconButton(onClick = onGenerate, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = stringResource(R.string.rides_ai_dialog_regenerate),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else if (onOpenAiSettings != null) {
                        IconButton(onClick = onOpenAiSettings, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = stringResource(R.string.rides_ai_setup_button),
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = stringResource(R.string.rides_action_notes),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (isGenerating) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.rides_ai_suggest_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (summaryText != null) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (!isGenerating) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (aiSummaryAvailable || onOpenAiSettings != null) {
                        val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        FilledTonalButton(
                            onClick = { if (aiSummaryAvailable) onGenerate() else onOpenAiSettings?.invoke() },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = if (aiSummaryAvailable) {
                                ButtonDefaults.filledTonalButtonColors()
                            } else {
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    contentColor = muted,
                                )
                            },
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    if (aiSummaryAvailable) R.string.rides_ai_suggest_button else R.string.rides_ai_setup_button
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.rides_action_add_note),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentsSection(
    segments: List<SegmentRow>,
    unit: RideDistanceUnit,
    zone: ZoneId,
    locale: Locale,
    onIntent: (RideDetailUiIntent) -> Unit,
) {
    Section(stringResource(R.string.rides_detail_segments), Icons.Default.Timeline) {
        for (segment in segments) {
            segment.gapBeforeMillis?.let {
                Text(
                    stringResource(R.string.rides_detail_gap, RideFormat.duration(it)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    time(segment.startMillis, zone, locale) + " – " + time(segment.endMillis, zone, locale) + "  ·  " +
                        RideFormat.distance(segment.distanceMeters, unit, locale),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onIntent(RideDetailUiIntent.SplitSegment(segment.id)) }) {
                    Text(stringResource(R.string.rides_action_split))
                }
            }
        }
    }
}

/** The ride's events, without the sampling changes, which say nothing to the rider. */
@Composable
private fun EventsSection(events: List<RideEvent>, zone: ZoneId, locale: Locale) {
    val shown = remember(events) { events.filterNot { it is RideEvent.SamplingChanged } }
    Section(stringResource(R.string.rides_detail_events), Icons.Default.History) {
        for (event in shown) {
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(eventIcon(event), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    time(event.timeMillis, zone, locale),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(64.dp),
                )
                Text(eventText(event), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * What the half stop shows with the map: which figure colours the route and its chart, the only one
 * in the detail, so a finger on it moves the marker the rider can see.
 */
@Composable
private fun MetricBlock(
    state: RideDetailUiState,
    locale: Locale,
    onIntent: (RideDetailUiIntent) -> Unit,
    replayDistanceMeters: Double? = null,
) {
    val onMove: (Double?) -> Unit = { onIntent(RideDetailUiIntent.MoveCursor(it)) }
    val unit = state.unit
    val xUnit = with(RideFormat) { unit.short }
    val xScale: (Double) -> Double = { RideUnits.distance(it, unit) }
    val speedPoints = remember(state.charts.speed, state.unit) { state.charts.speed.map { it.copy(y = RideUnits.speed(it.y, state.unit)) } }
    val activeHasPoints = when (state.coloring) {
        RideColoring.SPEED -> speedPoints.size >= 2
        RideColoring.ALTITUDE -> state.charts.altitude.size >= 2
        RideColoring.LEAN -> state.charts.lean.size >= 2
    }
    val effectiveCursorX = replayDistanceMeters ?: state.reading?.distanceMeters
    DetailCard(modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)) {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp)) {
            ColoringSelector(state.coloring, onIntent, Modifier.fillMaxWidth().padding(horizontal = 14.dp))
            AnimatedContent(
                targetState = Triple(state.coloring, state.loading, activeHasPoints),
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "metric chart",
            ) { (coloring, loading, hasPoints) ->
                if (!hasPoints && loading) {
                    val (titleRes, unitLabel) = when (coloring) {
                        RideColoring.SPEED -> R.string.rides_detail_speed_chart to with(RideFormat) { state.unit.speedShort }
                        RideColoring.ALTITUDE -> R.string.rides_detail_altitude_chart to "m"
                        RideColoring.LEAN -> R.string.rides_color_lean to "°"
                    }
                    ChartSkeleton(stringResource(titleRes), unitLabel)
                } else {
                    when (coloring) {
                        RideColoring.SPEED -> Chart(
                            title = stringResource(R.string.rides_detail_speed_chart),
                            points = speedPoints,
                            cursorX = effectiveCursorX,
                            cursorY = if (replayDistanceMeters != null) null else state.reading?.speedMps?.let { RideUnits.speed(it, state.unit) },
                            yUnit = with(RideFormat) { state.unit.speedShort },
                            xUnit = xUnit,
                            xScale = xScale,
                            fromZero = true,
                            locale = locale,
                            onMove = onMove,
                        )
                        RideColoring.ALTITUDE -> Chart(
                            title = stringResource(R.string.rides_detail_altitude_chart),
                            points = state.charts.altitude,
                            cursorX = effectiveCursorX,
                            // The line is the smoothed elevation, not the fix's raw altitude: read the line.
                            cursorY = null,
                            yUnit = "m",
                            xUnit = xUnit,
                            xScale = xScale,
                            fromZero = false,
                            locale = locale,
                            onMove = onMove,
                        )
                        RideColoring.LEAN -> Chart(
                            title = stringResource(R.string.rides_color_lean),
                            points = state.charts.lean,
                            cursorX = effectiveCursorX,
                            cursorY = null,
                            yUnit = "°",
                            xUnit = xUnit,
                            xScale = xScale,
                            fromZero = true,
                            locale = locale,
                            onMove = onMove,
                        )
                    }
                }
            }
        }
    }
}

/** Reserves the 150 dp chart slot with a subtle pulse while the track binary is read from disk. */
@Composable
private fun ChartSkeleton(title: String, yUnit: String) {
    val transition = rememberInfiniteTransition(label = "chart skeleton")
    val pulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
        label = "chart pulse",
    )
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                buildAnnotatedString {
                    append(title)
                    withStyle(SpanStyle(color = muted, fontWeight = FontWeight.Normal)) { append("  $yUnit") }
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().height(150.dp)) {
            val plotLeft = CHART_GUTTER.toPx()
            val top = 14.dp.toPx()
            val bottom = size.height - 20.dp.toPx()
            val hairline = 1.dp.toPx()
            for (i in 0..2) {
                val y = top + (bottom - top) * (i / 2f)
                drawLine(grid.copy(alpha = 0.35f), Offset(plotLeft, y), Offset(size.width, y), strokeWidth = hairline)
            }
            val barH = (bottom - top) * 0.42f
            drawRoundRect(
                color = fill.copy(alpha = pulse),
                topLeft = Offset(plotLeft, bottom - barH),
                size = androidx.compose.ui.geometry.Size(size.width - plotLeft, barH),
                cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
            )
        }
    }
}

@Composable
private fun ColoringSelector(coloring: RideColoring, onIntent: (RideDetailUiIntent) -> Unit, modifier: Modifier) {
    val options = listOf(
        Triple(RideColoring.SPEED, R.string.rides_color_speed, Icons.Default.Speed),
        Triple(RideColoring.ALTITUDE, R.string.rides_color_altitude, Icons.Default.Terrain),
        Triple(RideColoring.LEAN, R.string.rides_color_lean, Icons.Default.Architecture),
    )
    SingleChoiceSegmentedButtonRow(modifier) {
        options.forEachIndexed { index, (value, label, icon) ->
            SegmentedButton(
                selected = coloring == value,
                onClick = { onIntent(RideDetailUiIntent.SetColoring(value)) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = { SegmentedButtonDefaults.Icon(coloring == value) { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) } },
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

private data class StatCell(
    val label: Int,
    val value: String,
    val icon: ImageVector,
    val onClick: (() -> Unit)? = null,
)

@Composable
private fun StatsGrid(
    summary: RideSummary,
    unit: RideDistanceUnit,
    locale: Locale,
    onFocusMaxSpeed: (() -> Unit)? = null,
    onFocusMaxAltitude: (() -> Unit)? = null,
) {
    val cells = buildList {
        // Distance, duration and moving average are in the header; max lean is in the dial below.
        add(StatCell(R.string.rides_detail_moving, RideFormat.duration(summary.movingMillis), Icons.Default.Timer))
        summary.maxSpeedMps?.let { add(StatCell(R.string.rides_detail_max_speed, RideFormat.speed(it, unit, locale), Icons.Default.Speed, onFocusMaxSpeed)) }
        summary.elevation.gainMeters?.let { add(StatCell(R.string.rides_detail_climb, RideFormat.meters(it, locale), Icons.AutoMirrored.Filled.TrendingUp)) }
        summary.elevation.lossMeters?.let { add(StatCell(R.string.rides_detail_descent, RideFormat.meters(it, locale), Icons.AutoMirrored.Filled.TrendingDown)) }
        summary.elevation.maxMeters?.let { add(StatCell(R.string.rides_detail_max_altitude, RideFormat.meters(it, locale), Icons.Default.Terrain, onFocusMaxAltitude)) }
        add(StatCell(R.string.rides_detail_curves, (summary.curves.left + summary.curves.right).toString(), Icons.Default.Route))
        add(StatCell(R.string.rides_detail_curviness, curviness(summary.curves.curvinessDegreesPerKm, unit), Icons.Default.Timeline))
    }
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
    DetailCard {
        Column {
            val rows = cells.chunked(2)
            rows.forEachIndexed { rowIndex, row ->
                if (rowIndex > 0) HorizontalDivider(thickness = 0.5.dp, color = divider)
                if (row.size == 1) {
                    val cell = row.single()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (cell.onClick != null) Modifier.clickable(onClick = cell.onClick) else Modifier)
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            cell.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(cell.label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            styledMetricValue(cell.value, MaterialTheme.colorScheme.onSurfaceVariant),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        row.forEachIndexed { colIndex, cell ->
                            if (colIndex > 0) VerticalDivider(thickness = 0.5.dp, color = divider)
                            Column(
                                Modifier
                                    .weight(1f)
                                    .then(if (cell.onClick != null) Modifier.clickable(onClick = cell.onClick) else Modifier)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        cell.icon,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        stringResource(cell.label),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    styledMetricValue(cell.value, MaterialTheme.colorScheme.onSurfaceVariant),
                                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A line chart against distance; a finger on it moves the map's cursor. [points] carry metres on x
 * and the rider's unit on y; [xScale] turns metres into the rider's distance unit for the axis.
 * The header reads the maximum, or the value under the finger while there is one: [cursorY], the
 * recorded fix's own value when there is one, since the drawn line is downsampled.
 */
@Composable
private fun Chart(
    title: String,
    points: List<ChartPoint>,
    cursorX: Double?,
    cursorY: Double?,
    yUnit: String,
    xUnit: String,
    xScale: (Double) -> Double,
    fromZero: Boolean,
    locale: Locale,
    onMove: (Double?) -> Unit,
) {
    if (points.size < 2) return
    val minX = points.first().x
    val maxX = points.last().x
    val peak = remember(points) { points.maxBy { it.y } }
    val lowest = remember(points) { points.minOf { it.y } }
    val yTicks = remember(points, fromZero) { ChartAxis.ticks(if (fromZero) minOf(0.0, lowest) else lowest, peak.y) }
    val xTicks = remember(points, xScale) { ChartAxis.ticks(0.0, xScale(maxX), maxIntervals = 6).filter { it <= xScale(maxX) + 1e-9 } }
    val lowY = yTicks.first()
    val highY = yTicks.last()
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val surface = MaterialTheme.colorScheme.surface
    val axisStyle = MaterialTheme.typography.labelSmall.copy(color = muted)
    val measurer = rememberTextMeasurer()
    val number = remember(locale) { java.text.NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 } }
    fun formatY(value: Double): String {
        val formatted = number.format(value.roundToInt())
        return if (yUnit == "°") "$formatted°" else "$formatted $yUnit"
    }
    val reading = cursorX?.let { x ->
        "${formatY(cursorY ?: ChartAxis.valueAt(points, x))} · ${number.format(xScale(x))} $xUnit"
    } ?: stringResource(R.string.rides_chart_max, formatY(peak.y))
    // Read only while drawing: a finger on the chart redraws the cursor, never the cached line.
    val cursor = rememberUpdatedState(cursorX)
    val move by rememberUpdatedState(onMove)

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                buildAnnotatedString {
                    append(title)
                    withStyle(SpanStyle(color = muted, fontWeight = FontWeight.Normal)) { append("  $yUnit") }
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(reading, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = if (cursorX != null) ink else muted)
        }
        Spacer(Modifier.height(8.dp))
        val chartCd = stringResource(
            R.string.rides_cd_chart,
            title,
            "${number.format(lowest.roundToInt())} $yUnit",
            "${number.format(peak.y.roundToInt())} $yUnit",
        )
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .semantics { contentDescription = chartCd }
                .pointerInput(points) {
                    val gutter = CHART_GUTTER.toPx()
                    fun toDistance(x: Float) = minX + ((x - gutter) / (size.width - gutter)).coerceIn(0f, 1f) * (maxX - minX)
                    detectTapGestures { move(toDistance(it.x)) }
                }
                .pointerInput(points) {
                    val gutter = CHART_GUTTER.toPx()
                    fun toDistance(x: Float) = minX + ((x - gutter) / (size.width - gutter)).coerceIn(0f, 1f) * (maxX - minX)
                    // Horizontal only: a vertical swipe over the chart scrolls the page.
                    detectHorizontalDragGestures(
                        onDragStart = { move(toDistance(it.x)) },
                        onHorizontalDrag = { change, _ -> move(toDistance(change.position.x)) },
                    )
                }
                .drawWithCache {
                    // Built once per size, line and theme: the grid, the labels, the line and its ramp.
                    // The y values get a gutter of their own, so the line never runs over them.
                    val plotLeft = CHART_GUTTER.toPx()
                    val plotWidth = size.width - plotLeft
                    val axisBand = 20.dp.toPx()
                    val top = 14.dp.toPx()
                    val plotHeight = size.height - axisBand - top
                    val spanX = (maxX - minX).takeIf { it > 0 } ?: 1.0
                    fun x(meters: Double) = (plotLeft + (meters - minX) / spanX * plotWidth).toFloat()
                    fun y(value: Double) = (top + plotHeight - (value - lowY) / (highY - lowY) * plotHeight).toFloat()
                    val hairline = 1.dp.toPx()

                    // Recessive grid: one hairline per round value, its label sitting on it at the left.
                    val yLabels = yTicks.map { tick ->
                        val ty = y(tick)
                        val layout = measurer.measure(number.format(tick), axisStyle)
                        Triple(ty, layout, Offset(plotLeft - layout.size.width - 6.dp.toPx(), ty - layout.size.height / 2f))
                    }
                    val metersPerUnit = xScale(1.0).takeIf { it > 0 } ?: 1.0
                    val xLabels = xTicks.mapIndexed { i, tick ->
                        val label = number.format(tick) + if (i == xTicks.lastIndex) " $xUnit" else ""
                        val layout = measurer.measure(label, axisStyle)
                        val left = (x(tick / metersPerUnit) - layout.size.width / 2f).coerceIn(plotLeft, size.width - layout.size.width)
                        layout to Offset(left, size.height - layout.size.height)
                    }
                    val line = Path().apply {
                        moveTo(x(points.first().x), y(points.first().y))
                        for (i in 1 until points.size) lineTo(x(points[i].x), y(points[i].y))
                    }
                    val area = Path().apply {
                        addPath(line)
                        lineTo(x(points.last().x), y(lowY))
                        lineTo(x(points.first().x), y(lowY))
                        close()
                    }
                    // The map's ramp over the ride's own range, so a colour on the line is the colour of the
                    // route there; the strip by the values is its key.
                    val rampTop = y(peak.y)
                    val rampBottom = y(lowest).let { if (it - rampTop < 1f) rampTop + 1f else it }
                    val ramp = Brush.verticalGradient(
                        *RideRamp.STOPS.reversed().map { (f, c) -> (1f - f) to Color(c) }.toTypedArray(),
                        startY = rampTop,
                        endY = rampBottom,
                    )
                    val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val keyTopLeft = Offset(plotLeft - 4.dp.toPx(), rampTop)
                    val keySize = androidx.compose.ui.geometry.Size(3.dp.toPx(), rampBottom - rampTop)
                    val haloRadius = 6.dp.toPx()
                    val dotRadius = 4.dp.toPx()
                    val range = (peak.y - lowest).takeIf { it > 0 } ?: 1.0
                    fun rampAt(value: Double) = Color(RideRamp.colorAt(((value - lowest) / range).toFloat()))
                    fun DrawScope.dot(at: Offset, value: Double) {
                        drawCircle(surface, radius = haloRadius, center = at)
                        drawCircle(rampAt(value), radius = dotRadius, center = at)
                    }
                    onDrawBehind {
                        yLabels.forEach { (ty, layout, at) ->
                            drawLine(grid, Offset(plotLeft, ty), Offset(size.width, ty), strokeWidth = hairline)
                            drawText(layout, topLeft = at)
                        }
                        xLabels.forEach { (layout, at) -> drawText(layout, topLeft = at) }
                        drawPath(area, ramp, alpha = 0.18f)
                        drawPath(line, ramp, style = lineStroke)
                        drawRect(ramp, topLeft = keyTopLeft, size = keySize)
                        val cursorAt = cursor.value
                        if (cursorAt == null) {
                            dot(Offset(x(peak.x), y(peak.y)), peak.y)
                        } else {
                            val cx = x(cursorAt.coerceIn(minX, maxX))
                            val value = ChartAxis.valueAt(points, cursorAt)
                            drawLine(ink.copy(alpha = 0.6f), Offset(cx, top), Offset(cx, y(lowY)), strokeWidth = hairline)
                            dot(Offset(cx, y(value)), value)
                        }
                    }
                },
        )
    }
}

/**
 * The per-kilometre table, folded at first: a long ride has dozens of rows. Each row reads its
 * average speed, its time and its climb; the kilometre a stop began in carries the stop's dot.
 */
@Composable
private fun Splits(rows: List<SplitRow>, unit: RideDistanceUnit, locale: Locale) {
    var open by rememberSaveable { mutableStateOf(false) }
    val header = MaterialTheme.typography.labelSmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    DetailCard {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { open = !open }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Flag, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.rides_detail_splits) + "  ·  ${rows.size}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                val chevronRotation by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "splits chevron")
                Text(
                    stringResource(if (open) R.string.rides_detail_splits_hide else R.string.rides_detail_splits_show),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Default.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp).rotate(chevronRotation))
            }
            AnimatedVisibility(visible = open) {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    HorizontalDivider(thickness = 0.5.dp, color = divider)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Text("#", style = header, color = muted, modifier = Modifier.width(32.dp))
                        Text(stringResource(R.string.rides_detail_split_speed), style = header, color = muted, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.rides_detail_split_time), style = header, color = muted, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
                        Text(stringResource(R.string.rides_detail_split_climb), style = header, color = muted, textAlign = TextAlign.End, modifier = Modifier.width(72.dp))
                    }
                    val stopCue = stringResource(R.string.rides_cd_split_stop)
                    val body = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
                    rows.forEachIndexed { idx, row ->
                        if (idx > 0) HorizontalDivider(thickness = 0.5.dp, color = divider.copy(alpha = 0.5f))
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${row.index}", style = body, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(32.dp))
                            Text(row.speedMps?.let { RideFormat.speed(it, unit, locale) }.orEmpty(), style = body, modifier = Modifier.weight(1f))
                            Row(Modifier.width(84.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                if (row.stopped) {
                                    Icon(Icons.Default.PauseCircle, contentDescription = stopCue, tint = muted, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(RideFormat.pace(row.durationMillis), style = body, textAlign = TextAlign.End)
                            }
                            Text(
                                row.climbMeters?.let { RideFormat.signedMeters(it, locale) }.orEmpty(),
                                style = body,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(72.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun curviness(degreesPerKm: Double, unit: RideDistanceUnit): String {
    val perUnit = RideUnits.perDistance(degreesPerKm, unit).roundToInt()
    return if (unit == RideDistanceUnit.MILES) {
        stringResource(R.string.rides_detail_curviness_short_miles, perUnit)
    } else {
        stringResource(R.string.rides_detail_curviness_short, perUnit)
    }
}

@Composable
private fun Section(
    title: String,
    icon: ImageVector,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    DetailCard(onClick = onClick) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun Message(text: String, modifier: Modifier) {
    Text(text, modifier = modifier.fillMaxWidth().padding(24.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TextDialog(title: String, initial: String, singleLine: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = singleLine, minLines = if (singleLine) 1 else 4) },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.rides_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_action_cancel)) } },
    )
}

private fun eventIcon(event: RideEvent): ImageVector = when (event) {
    is RideEvent.Marker -> when (event.kind) {
        MarkerKind.CALL_INCOMING -> Icons.AutoMirrored.Filled.CallReceived
        MarkerKind.CALL_ANSWERED -> Icons.Default.Call
        MarkerKind.CALL_OUTGOING -> Icons.AutoMirrored.Filled.CallMade
        MarkerKind.MESSAGE_READ, MarkerKind.MESSAGE_SENT -> Icons.AutoMirrored.Filled.Message
        MarkerKind.NAV_STARTED, MarkerKind.NAV_ENDED -> Icons.Default.Navigation
        MarkerKind.MUSIC_TRACK_CHANGED -> Icons.Default.MusicNote
        MarkerKind.LINK_LOST -> Icons.Default.LinkOff
        MarkerKind.GNSS_GAP, MarkerKind.GNSS_DISABLED -> Icons.Default.GpsOff
        MarkerKind.LOCATION_NEEDS_APP -> Icons.Default.LocationOff
        MarkerKind.LOW_BATTERY -> Icons.Default.BatteryAlert
        MarkerKind.RIDER_BOOKMARK -> Icons.Default.Bookmark
        MarkerKind.RIDER_PAUSED -> Icons.Default.Pause
        MarkerKind.RIDER_RESUMED -> Icons.Default.PlayArrow
    }
    is RideEvent.Weather -> Icons.Default.Thermostat
    is RideEvent.SamplingChanged -> Icons.Default.Tune
}

@Composable
private fun eventText(event: RideEvent): String = when (event) {
    is RideEvent.Marker -> stringResource(
        when (event.kind) {
            MarkerKind.CALL_INCOMING -> R.string.rides_marker_call_incoming
            MarkerKind.CALL_ANSWERED -> R.string.rides_marker_call_answered
            MarkerKind.CALL_OUTGOING -> R.string.rides_marker_call_outgoing
            MarkerKind.MESSAGE_READ -> R.string.rides_marker_message_read
            MarkerKind.MESSAGE_SENT -> R.string.rides_marker_message_sent
            MarkerKind.NAV_STARTED -> R.string.rides_marker_nav_started
            MarkerKind.NAV_ENDED -> R.string.rides_marker_nav_ended
            MarkerKind.MUSIC_TRACK_CHANGED -> R.string.rides_marker_track_changed
            MarkerKind.LINK_LOST -> R.string.rides_marker_link_lost
            MarkerKind.GNSS_GAP -> R.string.rides_marker_gnss_gap
            MarkerKind.GNSS_DISABLED -> R.string.rides_marker_gnss_disabled
            MarkerKind.LOCATION_NEEDS_APP -> R.string.rides_marker_needs_app
            MarkerKind.LOW_BATTERY -> R.string.rides_marker_low_battery
            MarkerKind.RIDER_BOOKMARK -> R.string.rides_marker_bookmark
            MarkerKind.RIDER_PAUSED -> R.string.rides_marker_paused
            MarkerKind.RIDER_RESUMED -> R.string.rides_marker_resumed
        }
    )
    is RideEvent.Weather -> stringResource(R.string.rides_event_weather, event.celsius.roundToInt(), event.place.orEmpty()).trimEnd(',', ' ')
    is RideEvent.SamplingChanged -> stringResource(R.string.rides_event_sampling)
}

private fun dateTime(millis: Long, zone: ZoneId, locale: Locale): String = RideFormat.dateTime(millis, zone, locale)

private fun time(millis: Long, zone: ZoneId, locale: Locale): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(millis).atZone(zone))

/** [value], or the last non-null one it had: what a fading card keeps showing on its way out. */
@Composable
internal fun <T : Any> rememberLast(value: T?): T? {
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return value ?: last[0] as T?
}

@Preview(name = "Ride detail", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun RideDetailPreview() {
    OpenSABTheme {
        RideDetailScreen(RideDetailPreviewData.state(), MapBackdrop.OwnTrace, onIntent = {})
    }
}

private val CHART_GUTTER = 34.dp

/** The stop dot's colour, as the map draws it. */
