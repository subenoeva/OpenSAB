package com.opensab.app.ui.maintenance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.common.DatePickerDialog
import com.opensab.app.ui.rides.Group
import com.opensab.app.ui.rides.RideFormat.short
import com.opensab.app.ui.rides.SwitchRow
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.domain.maintenance.MaintenanceTask
import com.opensab.domain.maintenance.TaskStatus
import com.opensab.domain.settings.RideDistanceUnit
import java.time.LocalDate
import kotlin.math.abs

private data class TaskKey(val address: String, val kind: MaintenanceKind)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaintenanceScreen(
    state: MaintenanceUiState,
    onIntent: (MaintenanceUiIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf<TaskKey?>(null) }
    var confirming by remember { mutableStateOf<TaskKey?>(null) }
    var reading by remember { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { onIntent(MaintenanceUiIntent.Back) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.rides_cd_back))
                    }
                },
                title = { Text(stringResource(R.string.maintenance_title), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.loaded && state.bikes.isEmpty()) {
                item { Hint(stringResource(R.string.settings_no_paired_vehicles)) }
            }
            if (!state.rideLogOn && state.bikes.any { it.maintenance.enabled }) {
                item { Hint(stringResource(R.string.maintenance_log_off)) }
            }
            items(state.bikes, key = { it.address }) { bike ->
                BikeCard(
                    bike = bike,
                    unit = state.unit,
                    today = state.today,
                    onIntent = onIntent,
                    onReading = { reading = bike.address },
                    onEdit = { editing = TaskKey(bike.address, it) },
                    onDone = { confirming = TaskKey(bike.address, it) },
                )
            }
        }
    }

    fun bike(address: String): BikeMaintenance? = state.bikes.firstOrNull { it.address == address }?.maintenance

    reading?.let { address ->
        bike(address)?.let { bike ->
            OdometerDialog(
                bike = bike,
                unit = state.unit,
                onSave = {
                    onIntent(MaintenanceUiIntent.SetOdometer(address, it))
                    reading = null
                },
                onDismiss = { reading = null },
            )
        }
    }
    editing?.let { key ->
        bike(key.address)?.let { bike ->
            TaskDialog(
                task = bike.task(key.kind),
                showLastService = bike.readingMeters != null,
                unit = state.unit,
                today = state.today,
                onSave = {
                    onIntent(MaintenanceUiIntent.Edit(key.address, key.kind, it))
                    editing = null
                },
                onDismiss = { editing = null },
            )
        }
    }
    confirming?.let { key ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            destructive = true,
            title = { Text(stringResource(key.kind.labelRes())) },
            text = { Text(stringResource(R.string.maintenance_done_confirm)) },
            confirmButton = {
                Button(onClick = {
                    onIntent(MaintenanceUiIntent.MarkDone(key.address, key.kind))
                    confirming = null
                }) { Text(stringResource(R.string.maintenance_done)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.dialog_action_cancel)) } },
        )
    }
}

@Composable
private fun BikeCard(
    bike: MaintenanceBikeUi,
    unit: RideDistanceUnit,
    today: LocalDate,
    onIntent: (MaintenanceUiIntent) -> Unit,
    onReading: () -> Unit,
    onEdit: (MaintenanceKind) -> Unit,
    onDone: (MaintenanceKind) -> Unit,
) {
    val maintenance = bike.maintenance
    val locale = LocalLocale.current.platformLocale
    Group(null) {
        SwitchRow(bike.name, stringResource(R.string.maintenance_enabled_desc), maintenance.enabled) {
            onIntent(MaintenanceUiIntent.SetEnabled(bike.address, it))
        }
        if (!maintenance.enabled) return@Group
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Column(Modifier.fillMaxWidth().clickable(onClick = onReading).padding(vertical = 6.dp)) {
            Text(stringResource(R.string.maintenance_odometer), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            val distance = MaintenanceText.distance(maintenance.odometerMeters, unit, locale)
            Hint(if (maintenance.readingMeters == null) stringResource(R.string.maintenance_odometer_unset) else distance)
        }
        for (kind in MaintenanceKind.entries) {
            val task = maintenance.task(kind)
            TaskRow(
                kind = kind,
                task = task,
                status = maintenance.status(kind, today),
                unit = unit,
                onEdit = { onEdit(kind) },
                onDone = { onDone(kind) },
            )
        }
    }
}

@Composable
private fun TaskRow(
    kind: MaintenanceKind,
    task: MaintenanceTask,
    status: TaskStatus,
    unit: RideDistanceUnit,
    onEdit: () -> Unit,
    onDone: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onEdit).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(kind.labelRes()), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                statusText(task, status, unit),
                style = MaterialTheme.typography.bodySmall,
                color = when (status.level) {
                    MaintenanceLevel.OK -> MaterialTheme.colorScheme.onSurfaceVariant
                    MaintenanceLevel.SOON -> MaterialTheme.colorScheme.tertiary
                    MaintenanceLevel.DUE -> MaterialTheme.colorScheme.error
                },
            )
        }
        if (task.enabled) TextButton(onClick = onDone) { Text(stringResource(R.string.maintenance_done)) }
    }
}

@Composable
private fun statusText(task: MaintenanceTask, status: TaskStatus, unit: RideDistanceUnit): String {
    if (!task.enabled) return stringResource(R.string.maintenance_task_off)
    val locale = LocalLocale.current.platformLocale
    val parts = buildList {
        status.metersLeft?.let { left ->
            val distance = MaintenanceText.distance(abs(left), unit, locale)
            add(stringResource(if (left > 0) R.string.maintenance_distance_left else R.string.maintenance_distance_over, distance))
        }
        status.daysLeft?.let { left ->
            val date = MaintenanceText.date(task.dueEpochDay ?: 0, locale)
            add(
                when {
                    left > 0 -> pluralStringResource(R.plurals.maintenance_days_left, left.toInt(), left.toInt(), date)
                    left == 0L -> stringResource(R.string.maintenance_due_today)
                    else -> stringResource(R.string.maintenance_due_since, date)
                }
            )
        }
    }
    return if (parts.isEmpty()) stringResource(R.string.maintenance_no_limit) else parts.joinToString(" · ")
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NumberField(value: String, label: String, maxDigits: Int, suffix: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(MaintenanceText.digits(it, maxDigits)) },
        label = { Text(label) },
        suffix = suffix?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun OdometerDialog(bike: BikeMaintenance, unit: RideDistanceUnit, onSave: (Double) -> Unit, onDismiss: () -> Unit) {
    val current = bike.odometerMeters.takeIf { bike.readingMeters != null }
    var typed by remember { mutableStateOf(MaintenanceText.field(current, unit)) }
    val meters = MaintenanceText.meters(typed, current, unit)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.maintenance_odometer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint(stringResource(R.string.maintenance_odometer_help))
                NumberField(typed, stringResource(R.string.maintenance_odometer), MaintenanceText.MAX_DISTANCE_DIGITS, unit.short) { typed = it }
            }
        },
        confirmButton = {
            Button(enabled = meters != null, onClick = { meters?.let(onSave) }) { Text(stringResource(R.string.dialog_action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_action_cancel)) } },
    )
}

@Composable
private fun TaskDialog(
    task: MaintenanceTask,
    showLastService: Boolean,
    unit: RideDistanceUnit,
    today: LocalDate,
    onSave: ((MaintenanceTask) -> MaintenanceTask) -> Unit,
    onDismiss: () -> Unit,
) {
    var enabled by remember { mutableStateOf(task.enabled) }
    var every by remember { mutableStateOf(MaintenanceText.field(task.everyMeters, unit)) }
    var months by remember { mutableStateOf(task.everyMonths?.toString().orEmpty()) }
    var due by remember { mutableStateOf(task.dueEpochDay) }
    var last by remember { mutableStateOf(MaintenanceText.field(task.doneAtMeters, unit)) }
    var picking by remember { mutableStateOf(false) }
    val locale = LocalLocale.current.platformLocale

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(task.kind.labelRes())) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow(stringResource(R.string.maintenance_task_enabled), stringResource(R.string.maintenance_task_enabled_desc), enabled) { enabled = it }
                NumberField(every, stringResource(R.string.maintenance_every_distance), MaintenanceText.MAX_DISTANCE_DIGITS, unit.short) { every = it }
                NumberField(months, stringResource(R.string.maintenance_every_months), 3) { months = it }
                if (showLastService) {
                    NumberField(last, stringResource(R.string.maintenance_last_service), MaintenanceText.MAX_DISTANCE_DIGITS, unit.short) { last = it }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { picking = true }.padding(vertical = 8.dp)) {
                        Text(stringResource(R.string.maintenance_next_date), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Hint(due?.let { MaintenanceText.date(it, locale) } ?: stringResource(R.string.maintenance_no_date))
                    }
                    if (due != null) TextButton(onClick = { due = null }) { Text(stringResource(R.string.maintenance_clear_date)) }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave {
                    it.copy(
                        enabled = enabled,
                        everyMeters = MaintenanceText.meters(every, task.everyMeters, unit)?.takeIf { meters -> meters > 0 },
                        everyMonths = months.toIntOrNull()?.takeIf { count -> count > 0 }?.coerceAtMost(MaintenanceText.MAX_MONTHS),
                        dueEpochDay = due,
                        doneAtMeters = MaintenanceText.meters(last, task.doneAtMeters, unit) ?: task.doneAtMeters,
                    )
                }
            }) { Text(stringResource(R.string.dialog_action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_action_cancel)) } },
    )

    if (picking) DueDatePicker(due ?: today.toEpochDay(), onPick = { due = it; picking = false }, onDismiss = { picking = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DueDatePicker(initial: Long, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = MaintenanceText.pickerMillis(initial))
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = picker.selectedDateMillis != null,
                onClick = { picker.selectedDateMillis?.let { onPick(MaintenanceText.epochDay(it)) } },
            ) { Text(stringResource(R.string.dialog_action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_action_cancel)) } },
    ) { DatePicker(state = picker) }
}

@Preview(name = "Maintenance", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun MaintenancePreview() {
    val today = LocalDate.of(2026, 3, 1)
    OpenSABTheme {
        MaintenanceScreen(
            MaintenanceUiState(
                loaded = true,
                bikes = listOf(
                    MaintenanceBikeUi("02:00:00:00:00:01", "CB650R", BikeMaintenance.start(today, 0).withReading(24_310_000.0, 0)),
                    MaintenanceBikeUi("02:00:00:00:00:02", "Forza 750", BikeMaintenance()),
                ),
                today = today,
            ),
            onIntent = {},
        )
    }
}
