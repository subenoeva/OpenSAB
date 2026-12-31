package com.opensab.app.ui.scan

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.ConnectionProblemAction
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.icon
import com.opensab.app.ui.common.connectionProblemAction
import com.opensab.app.ui.common.openBluetoothSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VehicleScanScreen(
    state: VehicleScanUiState,
    onIntent: (VehicleScanUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    /** Self-updater banner, shown only when an update is actionable and not connected to the bike. */
    updateBanner: @Composable () -> Unit = {},
    /** The last ride of the log, after the motorcycles. Null leaves no room for it. */
    lastRide: (@Composable () -> Unit)? = null,
) {
    // The rider grants it on the permissions screen or in Android's settings, so coming back to
    // the foreground is the one reliable moment to read it again.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onIntent(VehicleScanUiIntent.RefreshPermissions)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.tab_bike),
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    if (state.isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 16.dp).size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding())
                .padding(horizontal = 16.dp)
        ) {
            updateBanner()

            val error = state.error
            if (error != null) {
                val context = LocalContext.current
                Spacer(modifier = Modifier.height(8.dp))
                ErrorBanner(
                    message = error.resolved(),
                    onDismiss = { onIntent(VehicleScanUiIntent.DismissError) },
                    onOpenBluetoothSettings = if (connectionProblemAction(error) == ConnectionProblemAction.OpenBluetoothSettings) {
                        { context.openBluetoothSettings() }
                    } else {
                        null
                    }
                )
            }

            // Missing the Bluetooth permission is not an error that happened: it is a state the
            // rider can leave, so it is said with a way out and not with a red banner.
            if (!state.blePermissionsGranted) {
                Spacer(modifier = Modifier.height(8.dp))
                PermissionsBanner(
                    onGrant = { onIntent(VehicleScanUiIntent.OpenPermissions) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Scan Action Button. Disabled without the permission rather than throwing to paint an
            // error: the banner above already says what is missing.
            Button(
                onClick = { onIntent(state.scanToggleIntent()) },
                enabled = state.blePermissionsGranted,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = OpenSabShapes.Control,
            ) {
                Icon(
                    imageVector = if (state.isScanning) Icons.AutoMirrored.Filled.BluetoothSearching else Icons.Default.Bluetooth,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (state.isScanning) stringResource(R.string.scan_button_stop) else stringResource(R.string.scan_button_start))
            }

            Spacer(modifier = Modifier.height(20.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp + paddingValues.calculateBottomPadding())
            ) {
                if (state.knownVehicles.isNotEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.scan_saved_motorcycles, state.knownVehicles.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    items(state.knownVehicles) { vehicle ->
                        val scannedDevice =
                            vehicle.asScannedDevice(fallbackName = stringResource(R.string.device_honda_motorcycle))
                        DeviceCard(
                            device = scannedDevice,
                            leadingIcon = vehicle.bodyStyle.icon(),
                            isPairing = state.isPairing(vehicle.macAddress),
                            connectionStep = state.connectionStep,
                            isEnabled = state.canConnect,
                            onConnect = { onIntent(VehicleScanUiIntent.ConnectToDevice(scannedDevice)) },
                            onCancel = { onIntent(VehicleScanUiIntent.CancelConnect) }
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }

                if (state.bondedDevices.isNotEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.scan_bonded_motorcycles),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    items(state.bondedDevices) { device ->
                        DeviceCard(
                            device = device,
                            leadingIcon = null,
                            isPairing = state.isPairing(device.address),
                            connectionStep = state.connectionStep,
                            isEnabled = state.canConnect,
                            onConnect = { onIntent(VehicleScanUiIntent.ConnectToDevice(device)) },
                            onCancel = { onIntent(VehicleScanUiIntent.CancelConnect) },
                            showSignal = false
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }

                item {
                    Text(
                        text = stringResource(R.string.scan_nearby_devices, state.scannedDevices.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                if (state.scannedDevices.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.isScanning) stringResource(R.string.scan_searching_placeholder) else stringResource(R.string.scan_idle_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(state.scannedDevices) { device ->
                        DeviceCard(
                            device = device,
                            leadingIcon = null,
                            isPairing = state.isPairing(device.address),
                            connectionStep = state.connectionStep,
                            isEnabled = state.canConnect,
                            onConnect = { onIntent(VehicleScanUiIntent.ConnectToDevice(device)) },
                            onCancel = { onIntent(VehicleScanUiIntent.CancelConnect) }
                        )
                    }
                }

                if (lastRide != null) item { lastRide() }
            }
        }
    }

    if (state.askClusterFor != null) {
        ClusterQuestionDialog(
            onAnswer = { onIntent(VehicleScanUiIntent.AnswerClusterDisplay(it)) },
            onDismiss = { onIntent(VehicleScanUiIntent.DismissClusterQuestion) }
        )
    }
}

@Preview(name = "Light Mode", showBackground = true)
@Preview(
    name = "Dark Mode",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun VehicleScanScreenPreview(
    @PreviewParameter(VehicleScanScreenPreviewProvider::class) state: VehicleScanUiState
) {
    OpenSABTheme {
        VehicleScanScreen(
            state = state,
            onIntent = {}
        )
    }
}
