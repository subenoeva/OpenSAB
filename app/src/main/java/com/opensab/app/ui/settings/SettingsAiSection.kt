package com.opensab.app.ui.settings

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.IconButton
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
import com.opensab.app.source.ai.ModelImportState
import com.opensab.app.source.ai.ModelSlot
import com.opensab.app.ui.common.AlertDialog
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.HardwareAiTier

@Composable
internal fun LocalAiSection(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
    onPickModel: () -> Unit = {},
) {
    val context = LocalContext.current
    val ai = state.settings.ai
    val modelState = state.aiModelState
    val hardware = state.aiDeviceHardware
    val downloadState = state.aiDownloadState
    val assist = state.aiLatestModel
    val inUse = state.aiModels.inUse
    val rows = aiModelRows(state)
    val isDownloading = downloadState is ModelDownloadState.Downloading ||
        downloadState is ModelDownloadState.Verifying
    val canToggleFeatures = inUse != null && state.supportsLocalAi && ai.enabled

    var rowToDelete by remember { mutableStateOf<AiModelRow?>(null) }
    var showMeteredConfirm by remember { mutableStateOf(false) }
    val importUi = aiImportUi(state)
    var importReplacing by remember { mutableStateOf<AiImportReplaces?>(null) }

    fun download() {
        if (hardware?.isMeteredNetwork == true) {
            showMeteredConfirm = true
        } else {
            onIntent(SettingsUiIntent.DownloadAiModel)
        }
    }

    fun triggerEnableOrDownload() {
        when (aiToggleAction(state)) {
            AiToggleAction.ENABLE -> onIntent(SettingsUiIntent.UpdateSettings { it.copy(ai = it.ai.copy(enabled = true)) })
            AiToggleAction.DOWNLOAD, AiToggleAction.CONFIRM_METERED -> download()
            AiToggleAction.NONE -> Unit
        }
    }

    SettingsCategory(
        title = stringResource(R.string.settings_ai_model_section),
        icon = Icons.Default.Memory,
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_ai_enable_title),
            subtitle = stringResource(R.string.settings_ai_enable_desc),
            checked = (ai.enabled && inUse != null) || isDownloading,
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
            // Its row says it.
            is AiModelState.Installed, is AiModelState.Ready -> null
            AiModelState.Loading -> stringResource(R.string.settings_ai_model_loading_desc)
            AiModelState.LowMemory -> stringResource(R.string.settings_ai_model_low_memory_desc)
            AiModelState.UnsupportedDevice -> stringResource(R.string.settings_ai_model_unsupported_desc)
            is AiModelState.Error -> stringResource(R.string.settings_ai_model_error_desc)
        }
        statusText?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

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

        rows.forEach { row ->
            AiModelRowItem(
                row = row,
                supported = state.supportsLocalAi,
                onUse = { onIntent(SettingsUiIntent.UseAiModel(row.slot, row.installId)) },
                onDownload = ::download,
                onDelete = { rowToDelete = row },
            )
            Spacer(Modifier.height(8.dp))
        }

        if (rows.isNotEmpty()) {
            if (inUse != null && state.supportsLocalAi) {
                Button(
                    onClick = { onIntent(SettingsUiIntent.TestAiModel) },
                    enabled = state.aiOperation == null,
                    modifier = Modifier.fillMaxWidth(),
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
            }
            if (offersOfficialUpdate(state)) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = ::download,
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
            val incompatibleHardware = hardware.takeIf { !state.canDownloadLatest }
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
                    enabled = aiToggleAction(state) != AiToggleAction.NONE,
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

        if (importUi.visible) {
            AiImportControls(
                importUi = importUi,
                importState = state.aiImportState,
                problem = state.aiImportProblem,
                onImport = { importUi.replaces?.let { importReplacing = it } ?: onPickModel() },
                onCancel = { onIntent(SettingsUiIntent.CancelAiModelImport) },
            )
        }

        when (val testStatus = state.aiModelTestStatus) {
            // With a model in use, its test button says it.
            AiModelTestStatus.Running -> if (inUse == null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.settings_ai_test_running),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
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
            null -> Unit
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

    // The row that was pressed, and not whichever is in use by the time it is confirmed.
    rowToDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { rowToDelete = null },
            destructive = true,
            title = { Text(stringResource(R.string.settings_ai_delete_confirm_title)) },
            text = {
                Text(
                    when (val notice = aiDeleteNotice(state, row)) {
                        AiDeleteNotice.TurnsAiOff -> stringResource(R.string.settings_ai_delete_confirm_body)
                        is AiDeleteNotice.KeepsOther -> stringResource(R.string.settings_ai_delete_keeps_other, notice.name)
                        AiDeleteNotice.NotInUse -> stringResource(R.string.settings_ai_delete_unused)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        rowToDelete = null
                        onIntent(SettingsUiIntent.DeleteAiModel(row.slot, row.installId))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.settings_ai_delete_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { rowToDelete = null }) {
                    Text(stringResource(R.string.dialog_action_cancel))
                }
            },
        )
    }

    importReplacing?.let { replaces ->
        AlertDialog(
            onDismissRequest = { importReplacing = null },
            title = { Text(stringResource(R.string.settings_ai_import_replace_title)) },
            text = {
                Text(
                    stringResource(
                        when (replaces) {
                            is AiImportReplaces.Approved -> R.string.settings_ai_import_replace_body
                            is AiImportReplaces.Candidate -> R.string.settings_ai_import_replace_pending_body
                        },
                        replaces.name,
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        importReplacing = null
                        onPickModel()
                    }
                ) {
                    Text(stringResource(R.string.settings_ai_import_replace_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { importReplacing = null }) {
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

@Composable
private fun AiImportControls(
    importUi: AiImportUi,
    importState: ModelImportState,
    @StringRes problem: Int?,
    onImport: () -> Unit,
    onCancel: () -> Unit,
) {
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = onImport, enabled = importUi.enabled, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.settings_ai_import_button))
    }
    if (importState is ModelImportState.Copying) {
        AiImportProgress(importState, onCancel)
    }
    // Here and not in a toast, which is gone by the time the rider is back from the picker.
    problem?.let {
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(it),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(
            if (importUi.blockedByBike) R.string.settings_ai_change_blocked else R.string.settings_ai_import_desc
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AiImportProgress(copying: ModelImportState.Copying, onCancel: () -> Unit) {
    val context = LocalContext.current
    val total = copying.totalBytes
    Spacer(Modifier.height(8.dp))
    if (total != null) {
        // Some providers say less than there is.
        val progress = (copying.bytesCopied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (total != null) {
                stringResource(
                    R.string.settings_ai_import_progress,
                    Formatter.formatShortFileSize(context, copying.bytesCopied),
                    Formatter.formatShortFileSize(context, total),
                )
            } else {
                stringResource(R.string.settings_ai_importing)
            },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onCancel) {
            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.dialog_action_cancel))
        }
    }
}

/** The actions go below the name where both do not fit, as with the largest text sizes. */
@Composable
private fun AiModelRowItem(
    row: AiModelRow,
    supported: Boolean,
    onUse: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val size = Formatter.formatShortFileSize(LocalContext.current, row.sizeBytes)
    val kind = stringResource(
        when (row.slot) {
            ModelSlot.OFFICIAL -> R.string.settings_ai_slot_official
            ModelSlot.IMPORTED -> R.string.settings_ai_slot_imported
        },
        size,
    )
    val status = when (row.status) {
        AiModelRowStatus.IN_USE -> stringResource(R.string.settings_ai_in_use)
        AiModelRowStatus.PENDING -> stringResource(R.string.settings_ai_pending)
        AiModelRowStatus.IDLE, AiModelRowStatus.NOT_INSTALLED -> null
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(text = row.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = listOfNotNull(kind, status).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (supported && row.status == AiModelRowStatus.NOT_INSTALLED) {
                TextButton(onClick = onDownload, enabled = row.canDownload) {
                    Text(stringResource(R.string.settings_ai_download_button))
                }
            }
            if (supported && (row.status == AiModelRowStatus.IDLE || row.status == AiModelRowStatus.PENDING)) {
                TextButton(onClick = onUse, enabled = row.canUse) {
                    Text(stringResource(R.string.settings_ai_use_button))
                }
            }
            if (row.status != AiModelRowStatus.NOT_INSTALLED) {
                IconButton(onClick = onDelete, enabled = row.canDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.settings_ai_delete_named, row.name),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
