package com.opensab.app.ui.backup

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.rides.Group
import com.opensab.app.ui.rides.ShareRide
import com.opensab.logging.Log
import java.time.LocalDate

/** Wires the system's document pickers: the app needs no storage permission. */
@Composable
fun BackupRoute(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel: BackupViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareRide.ZIP_MIME)) { uri ->
        viewModel.sendIntent(if (uri != null) BackupUiIntent.Export(uri.toString()) else BackupUiIntent.ExportCancelled)
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.sendIntent(BackupUiIntent.OpenBackup(uri.toString()))
    }
    val openGpx = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.sendIntent(BackupUiIntent.OpenGpx(uris.map { it.toString() }))
    }

    BackupScreen(
        state = state,
        onIntent = viewModel::sendIntent,
        onBack = onBack,
        onExport = { if (!pick { create.launch("OpenSAB backup ${LocalDate.now()}.zip") }) viewModel.sendIntent(BackupUiIntent.ExportCancelled) },
        // Any type: many file apps do not know .gpx, and some mislabel .zip. The content decides.
        onRestore = { pick { openBackup.launch(arrayOf("*/*")) } },
        onImportGpx = { pick { openGpx.launch(arrayOf("*/*")) } },
        modifier = modifier,
    )
}

private fun pick(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (e: ActivityNotFoundException) {
    Log.w("No document picker on this phone")
    false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    state: BackupUiState,
    onIntent: (BackupUiIntent) -> Unit,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onRestore: () -> Unit,
    onImportGpx: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.backup_cd_back))
                    }
                },
                title = { Text(stringResource(R.string.backup_title), fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.busy || state.result != null) {
                item(key = "status") { Status(state) }
            }
            if (state.waiting > 0) {
                item(key = "waiting") { WaitingRidesNotice(state.waiting) }
            }
            item(key = "export") {
                Group(stringResource(R.string.backup_export_title)) {
                    Description(R.string.backup_export_desc)
                    SensitiveBox(state.includeSensitive, enabled = !state.busy) { onIntent(BackupUiIntent.SetIncludeSensitive(it)) }
                    Button(onClick = onExport, enabled = !state.busy) { Text(stringResource(R.string.backup_export_action)) }
                }
            }
            item(key = "restore") {
                Group(stringResource(R.string.backup_restore_title)) {
                    Description(R.string.backup_restore_desc)
                    OutlinedButton(onClick = onRestore, enabled = !state.busy) { Text(stringResource(R.string.backup_restore_action)) }
                }
            }
            item(key = "gpx") {
                Group(stringResource(R.string.backup_gpx_title)) {
                    Description(R.string.backup_gpx_desc)
                    OutlinedButton(onClick = onImportGpx, enabled = !state.busy) { Text(stringResource(R.string.backup_gpx_action)) }
                }
            }
        }
    }

    state.confirmation?.let { confirmation ->
        AlertDialog(
            onDismissRequest = { onIntent(BackupUiIntent.Cancel) },
            // Restoring replaces the settings there are.
            destructive = true,
            title = { Text(stringResource(confirmation.title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    confirmation.lines.forEach { Text(it.text()) }
                }
            },
            confirmButton = {
                TextButton(onClick = { onIntent(BackupUiIntent.Confirm) }) { Text(stringResource(confirmation.action)) }
            },
            dismissButton = {
                TextButton(onClick = { onIntent(BackupUiIntent.Cancel) }) { Text(stringResource(R.string.dialog_action_cancel)) }
            },
        )
    }
}

@Composable
private fun Status(state: BackupUiState) {
    Group(null) {
        Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.busy) {
                Text(stringResource(R.string.backup_working), style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                val color = if (state.result?.failed == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                state.result?.lines?.forEach { Text(it.text(), style = MaterialTheme.typography.bodyLarge, color = color) }
            }
        }
    }
}

/** Also in the ride log, where the rider would miss them. */
@Composable
fun WaitingRidesNotice(count: Int) {
    Group(null) {
        Text(
            pluralStringResource(R.plurals.backup_waiting, count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun SensitiveBox(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Column(Modifier.padding(start = 12.dp)) {
            Text(stringResource(R.string.backup_sensitive), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.backup_sensitive_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (checked) {
        Text(
            stringResource(R.string.backup_sensitive_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Description(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun BackupLine.text(): String = when (this) {
    is BackupLine.Text -> if (arg == null) stringResource(id) else stringResource(id, arg)
    is BackupLine.Count -> pluralStringResource(id, count, count)
}

@Preview(name = "Backup", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun BackupPreview() {
    OpenSABTheme {
        BackupScreen(
            BackupUiState(
                includeSensitive = true,
                result = BackupResult(failed = false, lines = listOf(BackupLine.Count(R.plurals.backup_done_saved, 42))),
            ),
            onIntent = {}, onBack = {}, onExport = {}, onRestore = {}, onImportGpx = {},
        )
    }
}
