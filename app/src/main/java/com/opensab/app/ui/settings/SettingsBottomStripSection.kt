package com.opensab.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.MessagePreviewMode

/** What fills the bottom of the cluster when nothing more urgent does. They share the place and its warning. */
@Composable
internal fun BottomStripSection(
    settings: AppSettings,
    onIntent: (SettingsUiIntent) -> Unit
) {
    SettingsCategory(
        title = stringResource(R.string.settings_strip_category),
        icon = Icons.Default.Tv
    ) {
        Text(
            text = stringResource(R.string.settings_strip_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsSegmentedTabSelector(
            title = stringResource(R.string.settings_strip_message_title),
            // The choice can be made all the same, and is there for when it counts.
            subtitle = if (settings.inboundMessageMode == InboundMessageMode.IGNORE) {
                settings.messagePreviewMode.localizedDescription()
            } else {
                stringResource(R.string.settings_strip_message_unused)
            },
            options = MessagePreviewMode.entries,
            selected = settings.messagePreviewMode,
            optionLabel = { it.localizedLabel() },
            optionIcon = { mode ->
                when (mode) {
                    MessagePreviewMode.OFF -> Icons.Default.Block
                    MessagePreviewMode.SENDER -> Icons.Default.Person
                    MessagePreviewMode.SENDER_AND_TEXT -> Icons.AutoMirrored.Filled.Chat
                }
            },
            onSelect = { mode ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(messagePreviewMode = mode) })
            }
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_strip_music_title),
            subtitle = stringResource(R.string.settings_strip_music_desc),
            checked = settings.nowPlayingStrip,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(nowPlayingStrip = checked) })
            }
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_strip_ride_title),
            subtitle = stringResource(R.string.settings_strip_ride_desc),
            checked = settings.rideSummaryStrip,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(rideSummaryStrip = checked) })
            }
        )
    }
}
