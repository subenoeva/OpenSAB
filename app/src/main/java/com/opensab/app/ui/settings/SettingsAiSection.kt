package com.opensab.app.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.source.ai.AiModelTestStatus
import com.opensab.app.source.ai.ModelDownloadState
import com.opensab.app.source.ai.ModelSlot
import com.opensab.app.ui.common.AlertDialog
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.HardwareAiTier

@Composable
internal fun LocalAiSection(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
) {
    val context = LocalContext.current
    val ai = state.settings.ai
    val modelState = state.aiModelState
    val hardware = state.aiDeviceHardware
    val downloadState = state.aiDownloadState
    val assist = state.aiLatestModel
    val inUse = state.aiModels.inUse
    val installedName = inUse?.displayName ?: assist.displayName
    val installedSize = inUse?.sizeBytes ?: assist.sizeBytes

    val hasModel = modelState is AiModelState.Installed ||
        modelState is AiModelState.Ready ||
        modelState is AiModelState.Loading ||
        modelState is AiModelState.LowMemory ||
        modelState is AiModelState.Error
    val isDownloading = downloadState is ModelDownloadState.Downloading ||
        downloadState is ModelDownloadState.Verifying
    val isCompatible = hardware == null || AiModelCatalog.isCompatible(assist, hardware)
    val updateAvailable = hasModel &&
        !isDownloading &&
        isCompatible &&
        inUse?.catalogId != null &&
        inUse.catalogId != assist.id
    val canToggleFeatures = hasModel && modelState !is AiModelState.UnsupportedDevice && ai.enabled

    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showMeteredConfirm by remember { mutableStateOf(false) }

    fun triggerEnableOrDownload() {
        if (!isCompatible || isDownloading) return
        if (hasModel) {
            onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(enabled = true)) })
        } else if (hardware?.isMeteredNetwork == true) {
            showMeteredConfirm = true
        } else {
            onIntent(SettingsUiIntent.DownloadAiModel)
        }
    }

    SettingsCategory(
        title = stringResource(R.string.settings_ai_model_section),
        icon = Icons.Default.Memory,
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_ai_enable_title),
            subtitle = stringResource(R.string.settings_ai_enable_desc),
            checked = (ai.enabled && hasModel) || isDownloading,
            onCheckedChange = { checked ->
                if (checked) {
                    triggerEnableOrDownload()
                } else if (isDownloading) {
                    onIntent(SettingsUiIntent.CancelAiModelDownload)
                } else {
                    onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(enabled = false)) })
                }
            },
        )

        Spacer(Modifier.height(8.dp))

        val statusText = when (modelState) {
            AiModelState.NotInstalled -> stringResource(R.string.settings_ai_model_none_desc)
            is AiModelState.Installed, is AiModelState.Ready -> stringResource(
                R.string.settings_ai_model_installed_desc,
                installedName,
                Formatter.formatShortFileSize(context, installedSize),
            )
            AiModelState.Loading -> stringResource(R.string.settings_ai_model_loading_desc)
            AiModelState.LowMemory -> stringResource(R.string.settings_ai_model_low_memory_desc)
            AiModelState.UnsupportedDevice -> stringResource(R.string.settings_ai_model_unsupported_desc)
            is AiModelState.Error -> stringResource(R.string.settings_ai_model_error_desc)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        hardware?.let { hw ->
            Spacer(Modifier.height(6.dp))
            val tier = AiModelCatalog.classify(hw)
            val tierLabel = stringResource(
                when (tier) {
                    HardwareAiTier.UNSUPPORTED -> R.string.settings_ai_tier_unsupported
                    HardwareAiTier.LIGHT -> R.string.settings_ai_tier_light
                    HardwareAiTier.STANDARD -> R.string.settings_ai_tier_standard
                    HardwareAiTier.HIGH -> R.string.settings_ai_tier_high
                }
            )
            val freeStorage = Formatter.formatShortFileSize(context, hw.availableStorageBytes)
            val abiLabel = if (hw.isArm64) "arm64" else "32-bit"
            Text(
                text = stringResource(R.string.settings_ai_device_summary, hw.totalRamGb, abiLabel, freeStorage, tierLabel),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (downloadState is ModelDownloadState.Downloading) {
            Spacer(Modifier.height(12.dp))
            val progress = if (downloadState.totalBytes > 0L) {
                (downloadState.bytesDownloaded.toFloat() / downloadState.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else null
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.settings_ai_download_progress,
                        Formatter.formatShortFileSize(context, downloadState.bytesDownloaded),
                        Formatter.formatShortFileSize(context, downloadState.totalBytes),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onIntent(SettingsUiIntent.CancelAiModelDownload) }) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            }
        } else if (downloadState is ModelDownloadState.Verifying) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_ai_verifying_checksum),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        } else if (downloadState is ModelDownloadState.Failed) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_ai_download_failed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(12.dp))

        if (hasModel) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onIntent(SettingsUiIntent.TestAiModel) },
                    enabled = !isDownloading && state.aiModelTestStatus !is AiModelTestStatus.Running,
                    modifier = Modifier.weight(1f),
                ) {
                    if (state.aiModelTestStatus is AiModelTestStatus.Running) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_ai_test_running))
                    } else {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_ai_test_button))
                    }
                }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = !isDownloading,
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.settings_ai_delete_button),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (updateAvailable) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = {
                        if (hardware?.isMeteredNetwork == true) {
                            showMeteredConfirm = true
                        } else {
                            onIntent(SettingsUiIntent.DownloadAiModel)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.settings_ai_update_available,
                            assist.displayName,
                            Formatter.formatShortFileSize(context, assist.sizeBytes),
                        ),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        } else if (!isDownloading) {
            val incompatibleHardware = hardware.takeIf { !isCompatible }
            if (incompatibleHardware != null) {
                val reason = when {
                    !incompatibleHardware.isArm64 -> stringResource(R.string.settings_ai_model_unsupported_desc)
                    incompatibleHardware.totalRamGb < assist.minRamGb -> stringResource(R.string.settings_ai_incompatible_ram, assist.minRamGb)
                    else -> stringResource(R.string.settings_ai_incompatible_storage)
                }
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                FilledTonalButton(
                    onClick = { triggerEnableOrDownload() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.settings_ai_enable_and_download,
                            Formatter.formatShortFileSize(context, assist.sizeBytes),
                        ),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        when (val testStatus = state.aiModelTestStatus) {
            is AiModelTestStatus.Passed -> {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_ai_test_ok, testStatus.latencyMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            AiModelTestStatus.Failed -> {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.settings_ai_test_failed),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            else -> Unit
        }
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_ai_features_section),
        icon = Icons.Default.AutoAwesome,
        modifier = Modifier.alpha(if (canToggleFeatures) 1f else 0.55f),
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_ai_summary_title),
            subtitle = stringResource(R.string.settings_ai_summary_desc),
            checked = ai.summarizeLongMessages,
            onCheckedChange = { checked ->
                if (canToggleFeatures) {
                    onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(summarizeLongMessages = checked)) })
                }
            },
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_ai_replies_title),
            subtitle = stringResource(R.string.settings_ai_replies_desc),
            checked = ai.contextualQuickReplies,
            onCheckedChange = { checked ->
                if (canToggleFeatures) {
                    onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(contextualQuickReplies = checked)) })
                }
            },
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_ai_rides_title),
            subtitle = stringResource(R.string.settings_ai_rides_desc),
            checked = ai.rideSummaries,
            onCheckedChange = { checked ->
                if (canToggleFeatures) {
                    onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(rideSummaries = checked)) })
                }
            },
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            destructive = true,
            title = { Text(stringResource(R.string.settings_ai_delete_confirm_title)) },
            text = { Text(stringResource(R.string.settings_ai_delete_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        val slot = state.aiModels.active ?: ModelSlot.OFFICIAL
                        val installId = state.aiModels.approved?.installId?.takeIf { slot == ModelSlot.IMPORTED }
                        onIntent(SettingsUiIntent.DeleteAiModel(slot, installId))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.settings_ai_delete_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            },
        )
    }

    if (showMeteredConfirm) {
        AlertDialog(
            onDismissRequest = { showMeteredConfirm = false },
            title = { Text(stringResource(R.string.settings_ai_metered_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_ai_metered_body,
                        assist.displayName,
                        Formatter.formatShortFileSize(context, assist.sizeBytes),
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showMeteredConfirm = false
                        onIntent(SettingsUiIntent.DownloadAiModel)
                    }
                ) {
                    Text(stringResource(R.string.settings_ai_download_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { showMeteredConfirm = false }) {
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            },
        )
    }
}
