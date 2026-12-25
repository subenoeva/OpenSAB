package com.opensab.app.ui.settings

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.common.rememberFieldText
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.rememberPermissionRequest
import com.opensab.app.ui.permissions.resolveSystemScreen
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.rides.rememberPreciseLocationPrompt
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.safety.SosProblem
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun SafetySection(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
    contact: StateFlow<SosContact?>,
) {
    val safety = state.settings.safety
    var contactName by rememberFieldText(contact) { it?.name.orEmpty() }
    var contactPhone by rememberFieldText(contact) { it?.phone.orEmpty() }
    val written = contact.collectAsStateWithLifecycle().value

    val ask = rememberPermissionRequest { onIntent(SettingsUiIntent.RefreshPermissions) }

    SettingsCategory(
        title = stringResource(R.string.settings_hub_safety_title),
        icon = Icons.Default.HealthAndSafety,
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_safety_enable_title),
            subtitle = stringResource(R.string.settings_safety_enable_desc),
            checked = safety.enabled,
            onCheckedChange = { enabled ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(safety = it.safety.copy(enabled = enabled)) })
                if (enabled && !state.smsAllowed) ask(PermissionId.SEND_SMS)
            },
        )
        if (safety.enabled && state.sosProblems.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SosProblemsCard(state.sosProblems, onAllowSms = { ask(PermissionId.SEND_SMS) })
        }
    }

    if (safety.enabled && state.sosLocationGaps.isNotEmpty()) {
        val context = LocalContext.current
        // Coming back from either one resumes the screen, which reads the permissions again.
        val location = rememberPreciseLocationPrompt(rideLogOn = true)
        SosLocationNotices(
            gaps = state.sosLocationGaps,
            isBlocked = location.need == PreciseLocationNeed.OPEN_SETTINGS,
            onAllow = location.act,
            onTurnOn = { context.resolveSystemScreen(PermissionId.LOCATION_SERVICES)?.let(context::startActivity) },
        )
    }

    // Last: what is above keeps the SOS from being sent or from saying where.
    if (safety.enabled && state.batteryRestricted) {
        Spacer(Modifier.height(12.dp))
        PermissionNotice(
            title = stringResource(R.string.settings_safety_battery_title),
            body = stringResource(R.string.settings_safety_battery_desc),
            action = stringResource(R.string.settings_safety_battery_action),
            onAction = { ask(PermissionId.BATTERY_UNRESTRICTED) },
        )
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_safety_contact_section),
        icon = Icons.Default.Person,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = contactName,
                onValueChange = {
                    contactName = it
                    onIntent(SettingsUiIntent.EditSosContactName(it))
                },
                enabled = written != null,
                supportingText = if (written?.isNameLate == true) {
                    { Text(stringResource(R.string.settings_safety_contact_name_late)) }
                } else {
                    null
                },
                label = { Text(stringResource(R.string.settings_safety_contact_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactPhone,
                onValueChange = {
                    contactPhone = it
                    onIntent(SettingsUiIntent.EditSosContactPhone(it))
                },
                enabled = written != null,
                isError = written?.isPhoneLate == true,
                supportingText = if (written?.isPhoneLate == true) {
                    { Text(stringResource(R.string.settings_safety_contact_phone_late)) }
                } else {
                    null
                },
                label = { Text(stringResource(R.string.settings_safety_contact_phone_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.settings_safety_sensitivity_title),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrashSensitivity.entries.forEach { level ->
                    FilterChip(
                        selected = safety.sensitivity == level,
                        onClick = {
                            onIntent(
                                SettingsUiIntent.UpdateSettings { s ->
                                    s.copy(safety = s.safety.copy(sensitivity = level))
                                }
                            )
                        },
                        label = { Text(stringResource(level.labelRes())) },
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_safety_countdown_title),
                style = MaterialTheme.typography.labelLarge,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 45, 60).forEach { seconds ->
                    FilterChip(
                        selected = safety.normalizedCountdownSeconds() == seconds,
                        onClick = {
                            onIntent(
                                SettingsUiIntent.UpdateSettings { s ->
                                    s.copy(safety = s.safety.copy(countdownSeconds = seconds))
                                }
                            )
                        },
                        label = { Text("${seconds}s") },
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_safety_simulation_section),
        icon = Icons.Default.NotificationsActive,
    ) {
        Text(
            text = stringResource(R.string.settings_safety_simulation_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        when (val alert = state.crashAlertState) {
            is CrashAlertState.Countdown -> CancelAlertButton(
                alert = state.crashAlert,
                label = stringResource(
                    if (alert.isSimulation) {
                        R.string.settings_safety_cancel_countdown
                    } else {
                        R.string.settings_safety_cancel_real_countdown
                    },
                    alert.secondsRemaining,
                ),
                onIntent = onIntent,
            )
            CrashAlertState.SosRetryPending -> CancelAlertButton(
                alert = state.crashAlert,
                label = stringResource(R.string.settings_safety_cancel_retry),
                onIntent = onIntent,
            )
            CrashAlertState.SosSending -> Text(stringResource(R.string.settings_safety_sending_sos))
            else -> {
                OutlinedButton(
                    onClick = { onIntent(SettingsUiIntent.SimulateCrashAlert) },
                    enabled = alert is CrashAlertState.Idle,
                    shape = OpenSabShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_safety_simulate_button))
                }
            }
        }
    }
}

/** Tied to the run it shows: a press that began on one alert never lands on the next. */
@Composable
private fun CancelAlertButton(alert: AlertSnapshot, label: String, onIntent: (SettingsUiIntent) -> Unit) {
    val runId = alert.runId ?: return
    key(runId) {
        Button(
            onClick = {
                onIntent(
                    if (alert.state.isSimulationState()) {
                        SettingsUiIntent.CancelSimulatedCrashAlert(runId)
                    } else {
                        SettingsUiIntent.CancelCrashAlert(runId)
                    }
                )
            },
            shape = OpenSabShapes.Control,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(label)
        }
    }
}

@Composable
private fun SosProblemsCard(problems: List<SosProblem>, onAllowSms: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = OpenSabShapes.Control,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            problems.forEach { problem ->
                Text(text = stringResource(problem.descriptionRes()), style = MaterialTheme.typography.bodyMedium)
            }
            if (SosProblem.SMS_NOT_ALLOWED in problems) {
                Button(onClick = onAllowSms, shape = OpenSabShapes.Control) {
                    Text(stringResource(R.string.settings_safety_allow_sms))
                }
            }
        }
    }
}

/**
 * One notice for each thing that costs the place, with the way to fix it. Not in the colours of
 * [SosProblemsCard], which are for what keeps the SMS from being sent: both can be on screen, and these say
 * nothing about that.
 *
 * @param isBlocked Android no longer shows its dialog, and only the app's own settings page is left.
 */
@Composable
internal fun SosLocationNotices(gaps: List<SosLocationGap>, isBlocked: Boolean, onAllow: () -> Unit, onTurnOn: () -> Unit) {
    for (gap in gaps) {
        val isSwitch = gap == SosLocationGap.TURNED_OFF
        val description = stringResource(gap.descriptionRes())
        Spacer(Modifier.height(12.dp))
        PermissionNotice(
            title = stringResource(gap.titleRes()),
            body = if (isBlocked && !isSwitch) description + "\n\n" + stringResource(R.string.rides_precise_settings) else description,
            action = stringResource(
                when {
                    isSwitch -> R.string.settings_safety_turn_on_location
                    isBlocked -> R.string.rides_precise_open_settings
                    else -> R.string.rides_precise_allow
                }
            ),
            onAction = if (isSwitch) onTurnOn else onAllow,
        )
    }
}

private fun CrashSensitivity.labelRes(): Int = when (this) {
    CrashSensitivity.LOW -> R.string.settings_safety_sensitivity_low
    CrashSensitivity.NORMAL -> R.string.settings_safety_sensitivity_normal
    CrashSensitivity.HIGH -> R.string.settings_safety_sensitivity_high
}
