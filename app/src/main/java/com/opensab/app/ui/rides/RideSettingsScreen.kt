package com.opensab.app.ui.rides

import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.AlertDialog
import com.opensab.domain.ride.RideGnssMode
import com.opensab.domain.ride.store.RideRetention
import com.opensab.domain.settings.PrivateZone
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideMinimumDistance
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideSettingsScreen(
    state: RideSettingsUiState,
    onIntent: (RideSettingsUiIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var pendingRetention by remember { mutableStateOf<RideRetention?>(null) }
    fun update(transform: (com.opensab.domain.settings.RideSettings) -> com.opensab.domain.settings.RideSettings) =
        onIntent(RideSettingsUiIntent.Update(transform))

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { onIntent(RideSettingsUiIntent.Back) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.rides_cd_back))
                    }
                },
                title = { Text(stringResource(R.string.settings_rides_title), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Group(null) {
                    SwitchRow(
                        stringResource(R.string.settings_rides_enabled),
                        stringResource(R.string.settings_rides_enabled_desc),
                        settings.enabled,
                    ) { on -> update { it.copy(enabled = on) } }
                    if (!settings.enabled) {
                        Text(
                            stringResource(R.string.settings_rides_off_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_gnss), enabled = settings.enabled) {
                    Choices(
                        listOf(
                            RideGnssMode.PRECISE to R.string.settings_rides_gnss_precise,
                            RideGnssMode.BALANCED to R.string.settings_rides_gnss_balanced,
                            RideGnssMode.SAVER to R.string.settings_rides_gnss_saver,
                        ),
                        settings.gnssMode,
                        enabled = settings.enabled,
                    ) { mode -> update { it.copy(gnssMode = mode) } }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_merge), enabled = settings.enabled) {
                    var minutes by remember(settings.mergeWindowMinutes) { mutableFloatStateOf(settings.mergeWindowMinutes.toFloat()) }
                    Text(
                        if (minutes.roundToInt() == 0) stringResource(R.string.settings_rides_merge_never)
                        else stringResource(R.string.settings_rides_merge_value, minutes.roundToInt()),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = minutes,
                        onValueChange = { minutes = it },
                        valueRange = 0f..60f,
                        steps = 11,
                        enabled = settings.enabled,
                        onValueChangeFinished = { update { it.copy(mergeWindowMinutes = minutes.roundToInt()) } },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            stringResource(R.string.settings_rides_merge_min),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.settings_rides_merge_max),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_minimum), enabled = settings.enabled) {
                    TextChoices(
                        RideMinimumDistance.entries.map { minimum ->
                            minimum to if (minimum == RideMinimumDistance.OFF) {
                                stringResource(R.string.settings_rides_minimum_off)
                            } else {
                                stringResource(R.string.settings_rides_minimum_value, RideFormat.minimum(minimum, settings.distanceUnit))
                            }
                        },
                        settings.minimumDistance,
                        enabled = settings.enabled,
                    ) { chosen -> update { it.copy(minimumDistance = chosen) } }
                    Text(
                        stringResource(R.string.settings_rides_minimum_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            item {
                Group(null, enabled = settings.enabled) {
                    SwitchRow(
                        stringResource(R.string.settings_rides_notify),
                        stringResource(R.string.settings_rides_notify_desc),
                        settings.notifyOnSave,
                        enabled = settings.enabled,
                    ) { on -> update { it.copy(notifyOnSave = on) } }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_retention)) {
                    SegmentedChoices(
                        listOf(
                            RideRetention.FOREVER to R.string.settings_rides_retention_forever,
                            RideRetention.TWO_YEARS to R.string.settings_rides_retention_two_years,
                            RideRetention.ONE_YEAR to R.string.settings_rides_retention_one_year,
                        ),
                        settings.retention,
                    ) { retention ->
                        if (RetentionChange.deletes(settings.retention, retention) && state.rideCount > 0) {
                            pendingRetention = retention
                        } else {
                            update { it.copy(retention = retention) }
                        }
                    }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_units)) {
                    SegmentedChoices(
                        listOf(
                            RideDistanceUnit.KILOMETERS to R.string.settings_rides_units_km,
                            RideDistanceUnit.MILES to R.string.settings_rides_units_mi,
                        ),
                        settings.distanceUnit,
                    ) { unit -> update { it.copy(distanceUnit = unit) } }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_privacy)) {
                    var trim by remember(settings.exportTrimMeters) { mutableFloatStateOf(settings.exportTrimMeters.toFloat()) }
                    Text(stringResource(R.string.settings_rides_trim), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (trim.roundToInt() == 0) stringResource(R.string.settings_rides_trim_none)
                        else stringResource(R.string.settings_rides_trim_value, trim.roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = trim,
                        onValueChange = { trim = (it / 50f).roundToInt() * 50f },
                        valueRange = 0f..1_000f,
                        onValueChangeFinished = { update { it.copy(exportTrimMeters = trim.roundToInt()) } },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.settings_rides_zones), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    if (settings.privateZones.isEmpty()) {
                        Text(
                            stringResource(R.string.settings_rides_zones_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    for (zone in settings.privateZones) {
                        ZoneRow(zone) { onIntent(RideSettingsUiIntent.RemoveZone(zone)) }
                    }
                }
            }
            item {
                Group(stringResource(R.string.settings_rides_map)) {
                    SwitchRow(
                        stringResource(R.string.settings_rides_street_map),
                        stringResource(R.string.settings_rides_street_map_desc),
                        settings.streetMap,
                    ) { on -> update { it.copy(streetMap = on) } }
                }
            }
            item {
                val context = LocalContext.current
                Group(stringResource(R.string.settings_rides_storage)) {
                    Text(
                        stringResource(
                            R.string.settings_rides_storage_value,
                            pluralStringResource(R.plurals.rides_count, state.rideCount, state.rideCount),
                            Formatter.formatShortFileSize(context, state.diskBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(
                        Modifier.fillMaxWidth().clickable { confirmDeleteAll = true }.padding(vertical = 8.dp)
                    ) {
                        Text(
                            stringResource(R.string.settings_rides_delete_all),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(stringResource(R.string.settings_rides_delete_all_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    pendingRetention?.let { chosen ->
        AlertDialog(
            onDismissRequest = { pendingRetention = null },
            destructive = true,
            title = { Text(stringResource(R.string.settings_rides_retention_confirm_title)) },
            text = { Text(stringResource(R.string.settings_rides_retention_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRetention = null
                        update { it.copy(retention = chosen) }
                    },
                ) { Text(stringResource(R.string.settings_rides_retention_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingRetention = null }) { Text(stringResource(R.string.dialog_action_cancel)) } },
        )
    }

    if (confirmDeleteAll) {
        val word = stringResource(R.string.settings_rides_delete_all_word)
        var typed by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            destructive = true,
            title = { Text(stringResource(R.string.settings_rides_delete_all_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.settings_rides_delete_all_prompt, word))
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = typed.trim().equals(word, ignoreCase = true),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        confirmDeleteAll = false
                        onIntent(RideSettingsUiIntent.DeleteAll)
                    },
                ) { Text(stringResource(R.string.rides_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text(stringResource(R.string.dialog_action_cancel)) } },
        )
    }
}

@Composable
internal fun Group(title: String?, enabled: Boolean = true, content: @Composable () -> Unit) {
    Card(
        shape = com.opensab.app.ui.common.OpenSabShapes.Card,
        border = com.opensab.app.ui.common.openSabBorder(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.alpha(if (enabled) 1f else 0.38f).padding(16.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
            }
            content()
        }
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun <T> SegmentedChoices(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

@Composable
private fun <T> Choices(options: List<Pair<T, Int>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) =
    TextChoices(options.map { (value, label) -> value to stringResource(label) }, selected, enabled, onSelect)

@Composable
private fun <T> TextChoices(options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) {
    for ((value, label) in options) {
        Row(
            Modifier.fillMaxWidth().selectable(selected = value == selected, enabled = enabled, role = Role.RadioButton) { onSelect(value) }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = value == selected, onClick = null, enabled = enabled)
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ZoneRow(zone: PrivateZone, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.settings_rides_zone, zone.latitude, zone.longitude, zone.radiusMeters),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_rides_zone_remove))
        }
    }
}

@Preview(name = "Ride settings", widthDp = 360, heightDp = 1200, showBackground = true)
@Composable
private fun RideSettingsPreview() {
    OpenSABTheme {
        RideSettingsScreen(
            RideSettingsUiState(
                settings = com.opensab.domain.settings.RideSettings(privateZones = listOf(PrivateZone(42.5012, -8.8123, 300))),
                rideCount = 42,
                diskBytes = 12_400_000,
            ),
            onIntent = {},
        )
    }
}
