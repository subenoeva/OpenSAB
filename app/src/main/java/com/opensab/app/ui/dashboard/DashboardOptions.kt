package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.common.toCardUi
import com.opensab.app.ui.garage.GarageHoldCard
import com.opensab.app.ui.motion.SlidingText

@Composable
private fun DashboardUiState.vehicleName(): String =
    activeVehicle?.toCardUi()?.title?.ifBlank { null } ?: stringResource(R.string.device_honda_motorcycle)

/** Which motorcycle and how its link is doing. What the dash makes of the page is said over the page. */
@Composable
internal fun DashboardTitle(state: DashboardUiState) {
    Column {
        SlidingText(
            text = state.vehicleName(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        // The bar does not grow with the font, so with a large one the name has it to itself.
        if (LocalDensity.current.fontScale <= 1.3f) {
            SlidingText(
                text = stringResource(sessionStatusOf(state.sessionState)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun OptionsButton(open: Boolean, onClick: () -> Unit) {
    val folding = stringResource(if (open) R.string.vehicle_telemetry_open else R.string.vehicle_telemetry_closed)
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(64.dp).semantics { stateDescription = folding }) {
        Icon(
            imageVector = if (open) Icons.Default.Close else Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.dashboard_options),
            modifier = Modifier.size(32.dp)
        )
    }
}

/** What a missing permission takes away, in one line that leads to granting it. */
@Composable
internal fun MissingAccessLine(@StringRes text: Int, onOpen: () -> Unit) {
    Surface(
        shape = OpenSabShapes.Control,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClickLabel = stringResource(R.string.dashboard_open_permissions), onClick = onOpen)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SlidingText(
                text = stringResource(text),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

/** The link is being recovered, in one line with the way to give up on it. */
@Composable
internal fun ReconnectingLine(onStop: () -> Unit) {
    Surface(
        shape = OpenSabShapes.Control,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SlidingText(
                text = stringResource(R.string.dashboard_step_recovering_link),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onStop,
                shape = OpenSabShapes.Control,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.dashboard_stop_reconnecting), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/**
 * What is not for every moment of a ride: what is missing, the ride log, the garage and the way to end
 * the session. Disconnecting takes three deliberate touches.
 */
@Composable
internal fun DashboardOptions(
    state: DashboardUiState,
    onIntent: (DashboardUiIntent) -> Unit,
    rideChip: @Composable () -> Unit,
    severalFingers: () -> Boolean
) {
    var confirming by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!state.mediaAccessGranted) {
                PermissionNotice(
                    title = stringResource(R.string.dashboard_notification_access_missing),
                    body = stringResource(R.string.permission_notification_access_desc),
                    action = stringResource(R.string.dashboard_open_permissions),
                    onAction = { onIntent(DashboardUiIntent.OpenPermissions) }
                )
            }
            if (state.answeringBlocked) {
                PermissionNotice(
                    title = stringResource(R.string.call_answer_blocked_title),
                    body = stringResource(R.string.permission_answer_calls_desc),
                    action = stringResource(R.string.dashboard_open_permissions),
                    onAction = { onIntent(DashboardUiIntent.OpenPermissions) }
                )
            }
            rideChip()
            state.garage?.let { panel ->
                GarageHoldCard(
                    panel = panel,
                    onChoose = { onIntent(DashboardUiIntent.ChooseGarage(it)) },
                    onConfirm = { onIntent(DashboardUiIntent.ConfirmGarage(it)) },
                    severalFingers = severalFingers
                )
            }
            OutlinedButton(
                onClick = { confirming = true },
                shape = OpenSabShapes.Control,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
            ) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.dashboard_disconnect_button), style = MaterialTheme.typography.titleMedium)
            }
        }
    }

    if (confirming) {
        DisconnectDialog(
            name = state.vehicleName(),
            onConfirm = {
                confirming = false
                onIntent(DashboardUiIntent.Disconnect(state.sessionGeneration))
            },
            onDismiss = { confirming = false }
        )
    }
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
