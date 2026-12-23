package com.opensab.app.ui.rides

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.saveable.rememberSaveable
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.backup.WaitingRidesNotice
import com.opensab.app.ui.common.AlertDialog
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RidesScreen(
    state: RidesUiState,
    onIntent: (RidesUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    precise: PreciseLocationNeed = PreciseLocationNeed.NONE,
    onPrecise: () -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    // The search lives behind the bar's icon; a query typed in keeps it open.
    var searching by rememberSaveable { mutableStateOf(false) }
    val locale = Locale.getDefault()

    Scaffold(
        modifier = modifier,
        topBar = {
            if (state.selecting) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { onIntent(RidesUiIntent.ClearSelection) }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.rides_cd_clear_selection))
                        }
                    },
                    title = {
                        Text(
                            pluralStringResource(R.plurals.rides_selected, state.selection.size, state.selection.size),
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    actions = {
                        IconButton(onClick = { onIntent(RidesUiIntent.ExportSelected) }) {
                            Icon(Icons.Default.Share, contentDescription = stringResource(R.string.rides_export))
                        }
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.rides_delete))
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(stringResource(R.string.rides_title), fontWeight = FontWeight.Bold) },
                    actions = {
                        if (!state.noRidesAtAll) {
                            val open = searching || state.query.isNotEmpty()
                            IconButton(onClick = {
                                if (open) onIntent(RidesUiIntent.SetQuery(""))
                                searching = !open
                            }) {
                                Icon(
                                    if (open) Icons.Default.SearchOff else Icons.Default.Search,
                                    contentDescription = stringResource(if (open) R.string.rides_cd_search_close else R.string.rides_cd_search),
                                )
                            }
                        }
                        if (onOpenSettings != null) {
                            IconButton(onClick = onOpenSettings) {
                                Icon(
                                    Icons.Default.Settings,
                                    contentDescription = stringResource(R.string.settings_rides_title),
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (precise != PreciseLocationNeed.NONE) {
                item(key = "precise") { PreciseLocationBanner(precise, onPrecise) }
            }
            if (state.waiting > 0) {
                item(key = "waiting") { WaitingRidesNotice(state.waiting) }
            }
            state.live?.let { live ->
                item(key = "live") { LiveRideChip(live, state.unit, nowMillis = System.currentTimeMillis()) }
            }
            if (state.loaded && state.noRidesAtAll) {
                item(key = "empty") { EmptyLog(state.logEnabled) }
                return@LazyColumn
            }
            item(key = "header") { TotalsHeader(state, locale) { onIntent(RidesUiIntent.OpenStats) } }
            item(key = "search") { SearchAndFilters(state, searching || state.query.isNotEmpty(), onIntent) }
            if (state.months.isEmpty() && state.loaded) {
                item(key = "nomatch") {
                    Text(
                        stringResource(R.string.rides_no_match),
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            for (month in state.months) {
                item(key = "m-${month.month}") {
                    MonthHeader(month, state.unit, locale)
                }
                items(month.rides, key = { it.id }) { ride ->
                    RideCard(
                        ride = ride,
                        state = state,
                        locale = locale,
                        onClick = { onIntent(RidesUiIntent.Open(ride.id)) },
                        onLongClick = { onIntent(RidesUiIntent.ToggleSelection(ride.id)) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        val count = state.selection.size
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            destructive = true,
            title = { Text(pluralStringResource(R.plurals.rides_delete_title, count, count)) },
            text = { Text(stringResource(R.string.rides_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onIntent(RidesUiIntent.DeleteSelected)
                }) { Text(stringResource(R.string.rides_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.dialog_action_cancel)) }
            },
        )
    }
}

@Composable
private fun EmptyLog(enabled: Boolean) {
    val lineColor = MaterialTheme.colorScheme.primary
    val contourColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 64.dp, start = 28.dp, end = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(width = 160.dp, height = 96.dp)) {
            val w = size.width
            val h = size.height
            val contour = Path().apply {
                moveTo(w * 0.08f, h * 0.78f)
                cubicTo(w * 0.32f, h * 0.88f, w * 0.28f, h * 0.22f, w * 0.56f, h * 0.30f)
                cubicTo(w * 0.78f, h * 0.36f, w * 0.72f, h * 0.14f, w * 0.92f, h * 0.20f)
            }
            drawPath(
                contour,
                contourColor,
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))),
            )
            val route = Path().apply {
                moveTo(w * 0.14f, h * 0.76f)
                cubicTo(w * 0.36f, h * 0.74f, w * 0.34f, h * 0.32f, w * 0.56f, h * 0.38f)
                cubicTo(w * 0.74f, h * 0.42f, w * 0.72f, h * 0.20f, w * 0.86f, h * 0.22f)
            }
            drawPath(route, lineColor.copy(alpha = 0.25f), style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round))
            drawPath(route, lineColor, style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round))
            drawCircle(Color.White, radius = 6.dp.toPx(), center = Offset(w * 0.14f, h * 0.76f))
            drawCircle(Color(0xFF00C853), radius = 4.dp.toPx(), center = Offset(w * 0.14f, h * 0.76f))
            drawCircle(Color.White, radius = 6.dp.toPx(), center = Offset(w * 0.86f, h * 0.22f))
            drawCircle(Color(0xFFE53935), radius = 4.dp.toPx(), center = Offset(w * 0.86f, h * 0.22f))
        }
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.rides_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (enabled) R.string.rides_empty_body else R.string.rides_empty_off),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
/** One card for the month, the year under it, and the way into the statistics. */
private fun TotalsHeader(state: RidesUiState, locale: Locale, onOpenStats: () -> Unit) {
    val month = state.header.month
    val year = state.header.year
    Card(
        onClick = onOpenStats,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        val secondary = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.rides_header_month), style = MaterialTheme.typography.labelLarge, color = secondary)
                Text(
                    RideFormat.distance(month.distanceMeters, state.unit, locale),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    pluralStringResource(R.plurals.rides_count, month.rides, month.rides) + " · " + RideFormat.duration(month.durationMillis),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = secondary,
                )
                Text(
                    stringResource(
                        R.string.rides_header_year_line,
                        RideFormat.distance(year.distanceMeters, state.unit, locale),
                        pluralStringResource(R.plurals.rides_count, year.rides, year.rides),
                    ),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = secondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Icon(Icons.Default.BarChart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.rides_cd_stats), tint = secondary)
        }
    }
}

@Composable
private fun SearchAndFilters(state: RidesUiState, searching: Boolean, onIntent: (RidesUiIntent) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimatedVisibility(visible = searching) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { onIntent(RidesUiIntent.SetQuery(it)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = if (state.query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onIntent(RidesUiIntent.SetQuery("")) }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.rides_cd_search_close))
                        }
                    }
                } else {
                    null
                },
                placeholder = { Text(stringResource(R.string.rides_search_hint)) },
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.filter.favoritesOnly,
                onClick = { onIntent(RidesUiIntent.SetFilter(state.filter.copy(favoritesOnly = !state.filter.favoritesOnly))) },
                label = { Text(stringResource(R.string.rides_filter_favorites)) },
                leadingIcon = { Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
            if (state.showVehicle) {
                FilterChip(
                    selected = state.filter.vehicle == null,
                    onClick = { onIntent(RidesUiIntent.SetFilter(state.filter.copy(vehicle = null))) },
                    label = { Text(stringResource(R.string.rides_filter_all_bikes)) },
                )
                for (vehicle in state.vehicles) {
                    FilterChip(
                        selected = state.filter.vehicle == vehicle,
                        onClick = { onIntent(RidesUiIntent.SetFilter(state.filter.copy(vehicle = vehicle))) },
                        label = { Text(vehicle) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MonthHeader(month: RideMonth, unit: RideDistanceUnit, locale: Locale) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            month.month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) } + " " + month.month.year,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            RideFormat.distance(month.totals.distanceMeters, unit, locale) + " · " +
                pluralStringResource(R.plurals.rides_count, month.totals.rides, month.totals.rides),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RideCard(
    ride: RideDocument,
    state: RidesUiState,
    locale: Locale,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = ride.id in state.selection
    val summary = ride.summary
    Card(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(20.dp),
        border = if (selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        },
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RideThumbnail(
                preview = summary?.preview.orEmpty(),
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ride.title?.takeIf(String::isNotBlank) ?: dateTime(summary?.startMillis ?: 0L, state, locale),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (ride.favorite) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.Favorite, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    }
                }
                if (ride.title?.isNotBlank() == true) {
                    Text(dateTime(summary?.startMillis ?: 0L, state, locale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                if (summary != null) {
                    Text(
                        listOfNotNull(
                            RideFormat.distance(summary.distanceMeters, state.unit, locale),
                            RideFormat.duration(summary.durationMillis),
                            summary.averageMovingSpeedMps?.let { RideFormat.speed(it, state.unit, locale) },
                        ).joinToString("  ·  "),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Medium,
                    )
                }
                val extras = listOfNotNull(
                    summary?.weather?.let { "${it.startCelsius.roundToInt()} °C" },
                    ride.vehicleName.takeIf { state.showVehicle },
                )
                if (extras.isNotEmpty()) {
                    Text(extras.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun dateTime(millis: Long, state: RidesUiState, locale: Locale): String = RideFormat.dateTime(millis, state.zone, locale)

@Preview(name = "Rides, empty", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun RidesEmptyPreview() {
    OpenSABTheme { RidesScreen(RidesUiState(loaded = true), onIntent = {}) }
}

@Preview(name = "Rides, list", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun RidesListPreview() {
    OpenSABTheme { RidesScreen(RidesPreviewData.list(), onIntent = {}) }
}
