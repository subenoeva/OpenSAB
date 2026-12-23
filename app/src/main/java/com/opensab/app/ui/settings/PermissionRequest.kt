package com.opensab.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat

/**
 * Asks for [permission]. Once the system stops showing the dialog, the same call opens the app's
 * settings, which is the only place left to allow it. [onAnswered] reads the permission again.
 */
@Composable
internal fun rememberPermissionRequest(permission: String, onAnswered: () -> Unit): () -> Unit {
    val activity = LocalActivity.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        blocked = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        onAnswered()
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onAnswered() }
    return {
        if (blocked && activity != null) {
            settings.launch(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
            )
        } else {
            dialog.launch(permission)
        }
    }
}
