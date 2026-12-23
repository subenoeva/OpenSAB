package com.opensab.app.ui.permissions

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.edit
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.rides.PreciseLocationMemory
import timber.log.Timber

/**
 * Asks for a permission of [PermissionCatalog]: with the system's dialog, or on the screen of Android's
 * settings where it is granted.
 *
 * Android can refuse without showing anything, and the first tap would look broken. So a refusal nobody was
 * asked about opens a dialog that says what to do, drawn from here: a caller only has to ask. [onAnswered]
 * reads the permissions again, and is called on every way back.
 */
@Composable
internal fun rememberPermissionRequest(onAnswered: () -> Unit): (PermissionId) -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val probe = remember { AndroidPermissionProbe(context.applicationContext) }
    val restricted = remember { RestrictedSettings(probe, InstallRestrictionMemory(context.applicationContext)) }
    val entries = remember { PermissionCatalog.entriesFor(probe.sdkInt).associateBy { it.id } }

    var asked by rememberSaveable { mutableStateOf<PermissionId?>(null) }
    var couldExplain by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf<PermissionHelp?>(null) }

    fun answered() {
        onAnswered()
        val entry = entries[asked] ?: return
        help = restricted.helpAfter(
            entry = entry,
            isGranted = DefaultPermissionStatusReader(probe).statusOf(entry) == PermissionStatus.GRANTED,
            couldExplainBefore = couldExplain,
            canExplainNow = activity.canExplain(entry),
        )
    }

    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        // Empty is not a refusal: another question was already up.
        if (results.isEmpty()) onAnswered() else answered()
    }
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answered() }
    val appInfo = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onAnswered() }

    fun openAppInfo() {
        try {
            appInfo.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        } catch (e: ActivityNotFoundException) {
            Timber.w(e, "This phone has no page for the app in its settings")
        }
    }

    help?.let { shown ->
        PermissionHelpDialog(
            id = asked ?: return@let,
            help = shown,
            onOpenAppInfo = {
                help = null
                openAppInfo()
            },
            onDismiss = { help = null },
        )
    }

    return ask@{ id ->
        val entry = entries[id] ?: return@ask
        asked = id
        couldExplain = activity.canExplain(entry)
        if (entry.kind == PermissionKind.RUNTIME) {
            // The precise-location prompt tells a final denial from never asking by this flag:
            // asking here counts too, or its first tap would open a dialog the system skips.
            if (Manifest.permission.ACCESS_FINE_LOCATION in entry.permissions) {
                PreciseLocationMemory(context.applicationContext).recordAsk()
            }
            dialog.launch(entry.permissions.toTypedArray())
        } else {
            val intent = context.resolveSystemScreen(id)
            if (intent != null) {
                screen.launch(intent)
            } else {
                Timber.w("No system screen resolves for %s on this phone", id)
                openAppInfo()
            }
        }
    }
}

/** What to do about a permission Android did not even ask about, and the way to the app's page in its settings. */
@Composable
internal fun PermissionHelpDialog(id: PermissionId, help: PermissionHelp, onOpenAppInfo: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(id.titleRes())) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (text in help.textRes(id)) Text(stringResource(text))
            }
        },
        confirmButton = { TextButton(onClick = onOpenAppInfo) { Text(stringResource(R.string.permission_help_open_app_info)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_action_close)) } },
    )
}

private fun Activity?.canExplain(entry: PermissionEntry): Boolean =
    this != null && entry.permissions.any { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }

/** Kept for this install only: installing again from scratch brings the restriction back. */
private class InstallRestrictionMemory(private val context: Context) : RestrictionMemory {
    private val preferences = context.getSharedPreferences("restricted_settings", Context.MODE_PRIVATE)
    private val installedAt get() = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime

    override var lifted: Boolean
        get() = preferences.getLong(LIFTED_FOR, 0) == installedAt
        set(value) = preferences.edit { if (value) putLong(LIFTED_FOR, installedAt) else remove(LIFTED_FOR) }

    private companion object {
        const val LIFTED_FOR = "lifted_for_install"
    }
}
