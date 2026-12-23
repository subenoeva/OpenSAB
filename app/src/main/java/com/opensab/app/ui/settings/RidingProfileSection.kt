package com.opensab.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.riding.RidingModeAccess
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.RidingSetting

@Composable
internal fun RidingProfileItems(
    settings: AppSettings,
    onIntent: (SettingsUiIntent) -> Unit,
    offered: List<RidingSetting> = RidingModeAccess.settings,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsValueSelectorItem(
        title = stringResource(R.string.riding_profile_title),
        value = settings.ridingProfile.label(),
        subtitle = stringResource(R.string.riding_profile_desc),
        onClick = { choosing = true },
    )
    if (RidingSetting.AUTO_OPEN in offered) {
        SettingsSwitchItem(
            title = stringResource(R.string.riding_auto_open_title),
            subtitle = stringResource(R.string.riding_auto_open_desc),
            checked = settings.autoOpenRiding,
            onCheckedChange = { checked -> onIntent(SettingsUiIntent.UpdateSettings { it.copy(autoOpenRiding = checked) }) },
        )
    }
    if (choosing) {
        RidingProfileDialog(
            settings = settings,
            isQuestion = false,
            onApply = {
                choosing = false
                onIntent(SettingsUiIntent.ApplyRidingProfile(it))
            },
            onDismiss = { choosing = false },
            offered = offered,
        )
    }
}

/** Shows what each profile would change; nothing does until it is accepted. As a question, "no profile" is skipping it. */
@Composable
internal fun RidingProfileDialog(
    settings: AppSettings,
    isQuestion: Boolean,
    onApply: (RidingProfile?) -> Unit,
    onDismiss: () -> Unit,
    offered: List<RidingSetting> = RidingModeAccess.settings,
) {
    var selected by rememberSaveable { mutableStateOf(settings.ridingProfile) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isQuestion) R.string.riding_profile_question else R.string.riding_profile_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                if (isQuestion) Text(stringResource(R.string.riding_profile_question_desc))
                Column(Modifier.selectableGroup()) {
                    for (profile in if (isQuestion) RidingProfile.entries else RidingProfile.entries + null) {
                        ProfileOption(profile, selected == profile) { selected = profile }
                    }
                }
                if (selected != null) Outcome(settings, selected, offered)
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(selected) }, enabled = !isQuestion || selected != null) {
                Text(stringResource(R.string.riding_profile_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(if (isQuestion) R.string.rides_precise_not_now else R.string.dialog_action_cancel))
            }
        },
    )
}

@Composable
private fun ProfileOption(profile: RidingProfile?, isSelected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isSelected, onClick = null)
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(profile.label())
            val description = when (profile) {
                RidingProfile.MOUNT -> R.string.riding_profile_mount_desc
                RidingProfile.POCKET -> R.string.riding_profile_pocket_desc
                null -> R.string.riding_profile_none_desc
            }
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Outcome(settings: AppSettings, profile: RidingProfile?, offered: List<RidingSetting>) {
    val changes = RidingProfilePolicy.changes(settings, profile, offered)
    val kept = RidingProfilePolicy.kept(settings, profile, offered)
    if (changes.isEmpty()) {
        Text(stringResource(R.string.riding_profile_no_change))
    } else {
        Lines(R.string.riding_profile_changes, changes, RidingProfilePolicy.apply(settings, profile, offered))
    }
    if (kept.isNotEmpty()) Lines(R.string.riding_profile_kept, kept, settings)
}

@Composable
private fun Lines(heading: Int, lines: List<RidingSetting>, values: AppSettings) {
    Text(stringResource(heading), style = MaterialTheme.typography.labelLarge)
    for (line in lines) Text("• " + line.label() + ": " + line.valueIn(values), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun RidingProfile?.label(): String = stringResource(
    when (this) {
        RidingProfile.MOUNT -> R.string.riding_profile_mount
        RidingProfile.POCKET -> R.string.riding_profile_pocket
        null -> R.string.riding_profile_none
    }
)

@Composable
private fun RidingSetting.label(): String = stringResource(
    when (this) {
        RidingSetting.AUTO_OPEN -> R.string.riding_auto_open_title
        RidingSetting.SCREEN_ON -> R.string.settings_keep_screen_on_title
        RidingSetting.VOICE -> R.string.settings_voice_verbosity_title
    }
)

@Composable
private fun RidingSetting.valueIn(settings: AppSettings): String {
    @Composable
    fun switch(on: Boolean) = stringResource(if (on) R.string.settings_mode_on else R.string.settings_mode_off)
    return when (this) {
        RidingSetting.AUTO_OPEN -> switch(settings.autoOpenRiding) + " · " + stringResource(R.string.riding_auto_open_pending)
        RidingSetting.SCREEN_ON -> switch(settings.keepScreenOnWhileRiding)
        RidingSetting.VOICE -> settings.voiceVerbosity.localizedLabel()
    }
}
