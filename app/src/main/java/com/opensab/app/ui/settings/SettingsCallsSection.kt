package com.opensab.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.rememberPermissionRequest
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode

@Composable
internal fun CallsSection(
    settings: AppSettings,
    answeringBlocked: Boolean,
    onIntent: (SettingsUiIntent) -> Unit
) {
    SettingsCategory(
        title = stringResource(R.string.settings_category_calls),
        icon = Icons.Default.Call
    ) {
        SettingsSegmentedTabSelector(
            title = stringResource(R.string.settings_inbound_calls_title),
            subtitle = when (settings.inboundCallMode) {
                InboundCallMode.ALERT -> stringResource(R.string.settings_inbound_calls_alert_desc)
                InboundCallMode.IGNORE -> stringResource(R.string.settings_inbound_calls_ignore_desc)
            },
            options = InboundCallMode.entries,
            selected = settings.inboundCallMode,
            optionLabel = { mode ->
                when (mode) {
                    InboundCallMode.ALERT -> stringResource(R.string.settings_inbound_calls_alert)
                    InboundCallMode.IGNORE -> stringResource(R.string.settings_inbound_calls_ignore)
                }
            },
            optionIcon = { mode ->
                when (mode) {
                    InboundCallMode.ALERT -> Icons.Default.Call
                    InboundCallMode.IGNORE -> Icons.Default.NotificationsOff
                }
            },
            onSelect = { mode ->
                onIntent(SettingsUiIntent.UpdateSettings {
                    it.copy(inboundCallMode = mode)
                })
            }
        )
    }
    if (answeringBlocked) {
        Spacer(Modifier.height(12.dp))
        val ask = rememberPermissionRequest { onIntent(SettingsUiIntent.RefreshPermissions) }
        PermissionNotice(
            title = stringResource(R.string.call_answer_blocked_title),
            body = stringResource(R.string.permission_answer_calls_desc),
            action = stringResource(R.string.permission_grant_button),
            onAction = { ask(PermissionId.ANSWER_CALLS) }
        )
    }
}
