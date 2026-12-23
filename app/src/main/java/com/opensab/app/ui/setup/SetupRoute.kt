package com.opensab.app.ui.setup

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.permissions.resolveSystemScreen
import com.opensab.app.ui.rides.PreciseLocationMemory
import timber.log.Timber

/** The setup assistant with Android behind it: its dialogs, its screens and what they answered. */
@Composable
internal fun SetupRoute(viewModel: SetupViewModel, onLeave: () -> Unit, onNavigateToPermissions: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val isBlocked = activity != null && results.any { (permission, isGranted) ->
            !isGranted && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        }
        viewModel.sendIntent(SetupUiIntent.Answered(isBlocked))
    }
    // A screen of Android's reports nothing of use: what it changed is read again.
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = false))
    }

    LaunchedEffect(viewModel) { viewModel.sendIntent(SetupUiIntent.Open) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.sendIntent(SetupUiIntent.Refresh) }
    ObserveAsEvents(viewModel.uiEvents) { event ->
        when (event) {
            is SetupUiEvent.RequestRuntime -> {
                if (Manifest.permission.ACCESS_FINE_LOCATION in event.permissions) PreciseLocationMemory(context.applicationContext).recordAsk()
                dialog.launch(event.permissions.toTypedArray())
            }
            is SetupUiEvent.OpenSystemScreen -> {
                val intent = context.resolveSystemScreen(event.id)
                if (intent != null) {
                    screen.launch(intent)
                } else {
                    Timber.w("No system screen resolves for %s on this phone", event.id)
                    viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = false))
                }
            }
            SetupUiEvent.OpenAppSettings ->
                screen.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            SetupUiEvent.NavigateToPermissions -> onNavigateToPermissions()
            SetupUiEvent.Leave -> onLeave()
        }
    }

    val assistant = state.assistant
    BackHandler { if (assistant != null) viewModel.sendIntent(SetupUiIntent.Back(assistant.page)) }
    if (assistant != null) SetupScreen(assistant, state.players, viewModel::sendIntent)
}

/** The way back to an assistant that the motorcycle put aside, or that never found a moment to come up. */
@Composable
internal fun SetupCard(isHalfway: Boolean, onOpen: () -> Unit) {
    OpenSabCard(onClick = onOpen) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.setup_card_title), style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(if (isHalfway) R.string.setup_resume else R.string.setup_card_start),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
