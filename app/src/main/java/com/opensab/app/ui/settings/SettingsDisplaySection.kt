package com.opensab.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.opensab.app.R
import com.opensab.app.source.text.AppLanguageState
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.HoldDownAction

@Composable
internal fun DisplaySection(
    settings: AppSettings,
    appLanguage: AppLanguageState,
    onIntent: (SettingsUiIntent) -> Unit,
    onPickAppLanguage: () -> Unit,
    onPickClusterLanguage: () -> Unit,
    onPickVoiceLanguage: () -> Unit,
    onPickTheme: () -> Unit
) {
    SettingsCategory(
        title = stringResource(R.string.settings_category_display),
        icon = Icons.Default.Tv
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_keep_screen_on_title),
            subtitle = stringResource(R.string.settings_keep_screen_on_desc),
            checked = settings.keepScreenOnWhileRiding,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings {
                    it.copy(
                        keepScreenOnWhileRiding = checked
                    )
                })
            }
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_show_on_lock_screen_title),
            subtitle = stringResource(R.string.settings_show_on_lock_screen_desc),
            checked = settings.showOnLockScreen,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(showOnLockScreen = checked) })
            }
        )
        val (visibleEntries, totalEntries) = settings.rootMenuCounts()
        SettingsValueSelectorItem(
            title = stringResource(R.string.settings_root_menu_title),
            value = stringResource(
                R.string.settings_root_menu_summary,
                visibleEntries,
                totalEntries
            ),
            subtitle = stringResource(R.string.settings_root_menu_desc),
            onClick = { onIntent(SettingsUiIntent.OpenRootMenu) }
        )
        // The three together and in this order: each one follows the one above until it is chosen.
        SettingsValueSelectorItem(
            title = stringResource(R.string.settings_app_language_title),
            value = appLanguageLabel(appLanguage.chosen),
            subtitle = stringResource(
                if (appLanguage.isSelectable) R.string.settings_app_language_desc
                else R.string.settings_app_language_unsupported
            ),
            onClick = onPickAppLanguage,
            enabled = appLanguage.isSelectable
        )
        SettingsValueSelectorItem(
            title = stringResource(R.string.settings_cluster_language_title),
            value = clusterLanguageLabel(settings.clusterLanguageTag),
            subtitle = stringResource(R.string.settings_cluster_language_desc),
            onClick = onPickClusterLanguage
        )
        SettingsValueSelectorItem(
            title = stringResource(R.string.settings_voice_language_title),
            value = voiceLanguageLabel(settings.voiceLanguageTag),
            subtitle = stringResource(R.string.settings_voice_language_desc),
            onClick = onPickVoiceLanguage
        )
        val garageHasNothingToOpen =
            settings.holdDownAction == HoldDownAction.GARAGE && settings.garage.actions.isEmpty()
        SettingsSegmentedTabSelector(
            title = stringResource(R.string.settings_hold_down_title),
            subtitle = stringResource(
                if (garageHasNothingToOpen) R.string.settings_hold_down_garage_empty
                else R.string.settings_hold_down_desc
            ),
            options = HoldDownAction.entries,
            selected = settings.holdDownAction,
            optionLabel = { action ->
                when (action) {
                    HoldDownAction.MUTE -> stringResource(R.string.settings_hold_down_mute_label)
                    HoldDownAction.GARAGE -> stringResource(R.string.settings_hold_down_garage_label)
                    HoldDownAction.SWITCH_MUSIC_NAVIGATION ->
                        stringResource(R.string.settings_hold_down_switch_label)
                }
            },
            optionIcon = { action ->
                when (action) {
                    HoldDownAction.MUTE -> Icons.AutoMirrored.Filled.VolumeOff
                    HoldDownAction.GARAGE -> Icons.Default.Garage
                    HoldDownAction.SWITCH_MUSIC_NAVIGATION -> Icons.Default.SwapHoriz
                }
            },
            onSelect = { action ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(holdDownAction = action) })
            }
        )
        SettingsValueSelectorItem(
            title = stringResource(R.string.settings_theme_title),
            value = settings.themeMode.localizedLabel(),
            subtitle = stringResource(R.string.settings_theme_desc),
            onClick = onPickTheme
        )
    }
}
