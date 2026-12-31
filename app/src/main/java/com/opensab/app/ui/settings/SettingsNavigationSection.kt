package com.opensab.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Timer
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.opensab.app.R
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.NavigationStripMode

@Composable
internal fun NavigationSection(
    settings: AppSettings,
    onIntent: (SettingsUiIntent) -> Unit
) {
    SettingsCategory(
        title = stringResource(R.string.settings_category_navigation),
        icon = Icons.Default.Directions
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_intercept_gps_title),
            subtitle = stringResource(R.string.settings_intercept_gps_desc),
            checked = settings.interceptGpsNotifications,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings {
                    it.copy(
                        interceptGpsNotifications = checked
                    )
                })
            }
        )
        SettingsSegmentedTabSelector(
            title = stringResource(R.string.settings_nav_strip_title),
            subtitle = settings.navigationStripMode.localizedDescription(),
            options = NavigationStripMode.entries,
            selected = settings.navigationStripMode,
            optionLabel = { it.localizedLabel() },
            optionIcon = { mode ->
                when (mode) {
                    NavigationStripMode.ALWAYS -> Icons.Default.DoneAll
                    NavigationStripMode.WHEN_NEEDED -> Icons.Default.Timer
                    NavigationStripMode.OFF -> Icons.Default.Block
                }
            },
            onSelect = { mode ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(navigationStripMode = mode) })
            }
        )
    }
}
