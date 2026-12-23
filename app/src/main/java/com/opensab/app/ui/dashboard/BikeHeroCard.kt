package com.opensab.app.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.icon
import com.opensab.app.ui.common.toCardUi
import com.opensab.sab.session.vehicle.BodyStyle
import com.opensab.sab.session.vehicle.KnownVehicle

/**
 * Which motorcycle, how its link is doing and the way to end it.
 *
 * Disconnecting takes three deliberate touches, and what they have open belongs to the session they
 * were made on: another one, a rotation or [canDisconnect] going away closes it. Hence `remember`
 * and not `rememberSaveable`.
 *
 * @param previous the link is not up, so this is the last motorcycle and not the connected one.
 */
@Composable
internal fun BikeHeroCard(
    vehicle: KnownVehicle?,
    previous: Boolean,
    status: SessionStatus,
    sessionGeneration: Long,
    canDisconnect: Boolean,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier
) {
    var optionsOpen by remember(sessionGeneration, canDisconnect) { mutableStateOf(false) }
    var confirming by remember(sessionGeneration, canDisconnect) { mutableStateOf(false) }
    val card = vehicle?.toCardUi()
    val name = card?.title?.ifBlank { null } ?: stringResource(R.string.device_honda_motorcycle)

    OpenSabCard(modifier) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // The outline is the first thing to go when a large font needs the width.
                if (LocalDensity.current.fontScale <= 1.3f) {
                    Icon(
                        imageVector = (vehicle?.bodyStyle ?: BodyStyle.GENERIC).icon(),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(64.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (previous && vehicle != null) Secondary(stringResource(R.string.dashboard_previous_vehicle))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    card?.seriesBesidesTitle?.let { Secondary(stringResource(R.string.dashboard_series, it)) }
                }
                if (canDisconnect) {
                    val folding = stringResource(
                        if (optionsOpen) R.string.vehicle_telemetry_open else R.string.vehicle_telemetry_closed
                    )
                    IconButton(
                        onClick = { optionsOpen = !optionsOpen },
                        modifier = Modifier.size(64.dp).semantics { stateDescription = folding }
                    ) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.dashboard_options))
                    }
                }
            }
            if (canDisconnect && optionsOpen) {
                OutlinedButton(
                    onClick = { confirming = true },
                    shape = OpenSabShapes.Control,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).heightIn(min = 64.dp)
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.dashboard_disconnect_button), style = MaterialTheme.typography.titleMedium)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DeliveryDisclosure(status, sessionGeneration)
        }
    }

    if (canDisconnect && confirming) {
        DisconnectDialog(
            name = name,
            onConfirm = {
                confirming = false
                optionsOpen = false
                onDisconnect()
            },
            onDismiss = { confirming = false }
        )
    }
}

@Composable
private fun Secondary(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DisconnectDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    // The window is still there for a moment after it is dismissed, and takes a second touch.
    var answered by remember { mutableStateOf(false) }
    fun once(answer: () -> Unit) {
        if (answered) return
        answered = true
        answer()
    }
    AlertDialog(
        onDismissRequest = { once(onDismiss) },
        destructive = true,
        title = { Text(stringResource(R.string.dashboard_disconnect_title, name)) },
        text = { Text(stringResource(R.string.dashboard_disconnect_desc)) },
        // The prominent one is the one that changes nothing.
        confirmButton = {
            OutlinedButton(
                onClick = { once(onConfirm) },
                shape = OpenSabShapes.Control,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = 64.dp)
            ) { Text(stringResource(R.string.dashboard_disconnect_confirm)) }
        },
        dismissButton = {
            Button(onClick = { once(onDismiss) }, shape = OpenSabShapes.Control, modifier = Modifier.heightIn(min = 64.dp)) {
                Text(stringResource(R.string.dialog_action_cancel))
            }
        }
    )
}
