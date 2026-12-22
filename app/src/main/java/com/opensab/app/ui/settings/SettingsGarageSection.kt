package com.opensab.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageHttpMethod
import java.util.UUID

@Composable
internal fun GarageSection(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
) {
    val garage = state.settings.garage
    var editingAction by remember { mutableStateOf<GarageAction?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    SettingsCategory(
        title = stringResource(R.string.settings_hub_garage_title),
        icon = Icons.Default.Garage,
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_garage_enable_title),
            subtitle = stringResource(R.string.settings_garage_enable_desc),
            checked = garage.enabled,
            onCheckedChange = { enabled ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(garage = it.garage.copy(enabled = enabled)) })
            },
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_garage_root_menu_title),
            subtitle = stringResource(R.string.settings_garage_root_menu_desc),
            checked = garage.inRootMenu,
            onCheckedChange = { shown ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(garage = it.garage.copy(inRootMenu = shown)) })
            },
        )
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_garage_actions_section),
        icon = Icons.Default.PlayArrow,
    ) {
        if (garage.actions.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_garage_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                garage.actions.forEach { action ->
                    GarageActionCard(
                        action = action,
                        isTesting = state.garageTestingActionId == action.id,
                        onTest = { onIntent(SettingsUiIntent.TestGarageAction(action)) },
                        onEdit = {
                            editingAction = action
                            showEditor = true
                        },
                        onDelete = { onIntent(SettingsUiIntent.DeleteGarageAction(action.id)) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Button(
            onClick = {
                editingAction = null
                showEditor = true
            },
            shape = OpenSabShapes.Control,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_garage_add_action))
        }
    }

    if (showEditor) {
        GarageActionEditorDialog(
            initial = editingAction,
            onSave = { action, token ->
                onIntent(SettingsUiIntent.SaveGarageAction(action, token))
                showEditor = false
            },
            onDismiss = { showEditor = false },
        )
    }
}

@Composable
private fun GarageActionCard(
    action: GarageAction,
    isTesting: Boolean,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    OpenSabCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = action.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${action.method.name} · ${action.url}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                action.geofence?.let { fence ->
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.settings_garage_geofence_badge, fence.radiusMeters),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onTest,
                enabled = !isTesting,
                shape = OpenSabShapes.Control,
            ) {
                if (isTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.settings_garage_test_button))
                }
            }
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = stringResource(R.string.settings_garage_edit_action),
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.settings_garage_delete_action),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun GarageActionEditorDialog(
    initial: GarageAction?,
    onSave: (GarageAction, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.url.orEmpty()) }
    var method by remember(initial) { mutableStateOf(initial?.method ?: GarageHttpMethod.POST) }
    var token by remember(initial) { mutableStateOf("") }
    var body by remember(initial) { mutableStateOf(initial?.body.orEmpty()) }
    var useGeofence by remember(initial) { mutableStateOf(initial?.geofence != null) }
    var latText by remember(initial) { mutableStateOf(initial?.geofence?.latitude?.toString().orEmpty()) }
    var lonText by remember(initial) { mutableStateOf(initial?.geofence?.longitude?.toString().orEmpty()) }
    var radiusText by remember(initial) {
        mutableStateOf((initial?.geofence?.radiusMeters ?: GarageGeofence.DEFAULT_RADIUS_METERS).toString())
    }

    val parsedFence = if (useGeofence) {
        val lat = latText.trim().toDoubleOrNull()
        val lon = lonText.trim().toDoubleOrNull()
        val radius = radiusText.trim().toIntOrNull()
        if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
            GarageGeofence(
                latitude = lat,
                longitude = lon,
                radiusMeters = (radius ?: GarageGeofence.DEFAULT_RADIUS_METERS).coerceIn(
                    GarageGeofence.MIN_RADIUS_METERS,
                    GarageGeofence.MAX_RADIUS_METERS,
                ),
            )
        } else {
            null
        }
    } else {
        null
    }

    val urlValid = url.trim().startsWith("http://", ignoreCase = true) ||
        url.trim().startsWith("https://", ignoreCase = true)
    val canSave = name.isNotBlank() && urlValid && (!useGeofence || parsedFence != null)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.settings_garage_add_action
                    else R.string.settings_garage_edit_action
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.settings_garage_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.settings_garage_url_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GarageHttpMethod.entries.forEach { option ->
                        FilterChip(
                            selected = method == option,
                            onClick = { method = option },
                            label = { Text(option.name) },
                        )
                    }
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(stringResource(R.string.settings_garage_token_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (method == GarageHttpMethod.POST) {
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text(stringResource(R.string.settings_garage_body_label)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_garage_geofence_toggle),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = useGeofence, onCheckedChange = { useGeofence = it })
                }
                if (useGeofence) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = latText,
                            onValueChange = { latText = it },
                            label = { Text(stringResource(R.string.settings_garage_lat_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = lonText,
                            onValueChange = { lonText = it },
                            label = { Text(stringResource(R.string.settings_garage_lon_label)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedTextField(
                        value = radiusText,
                        onValueChange = { radiusText = it },
                        label = { Text(stringResource(R.string.settings_garage_radius_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val saved = GarageAction(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        name = name.trim(),
                        url = url.trim(),
                        method = method,
                        body = if (method == GarageHttpMethod.POST) body.trim().ifEmpty { null } else null,
                        geofence = parsedFence,
                    )
                    onSave(saved, token.trim().ifEmpty { null })
                },
                enabled = canSave,
            ) {
                Text(stringResource(R.string.dialog_action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_action_cancel))
            }
        },
    )
}
