package com.opensab.app.ui.dashboard

import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.BuildConfig
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.ClusterBadge
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabSectionHeader
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.common.toCardUi
import com.opensab.app.ui.dashboard.mirror.ClusterMirrorCard
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState

@Composable
fun DashboardLiveScreen(
    state: DashboardUiState,
    onIntent: (DashboardUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    /** The ride log's chip: outside the mirror card, which is only what the cluster shows. */
    rideChip: @Composable () -> Unit = {},
    /** Self-updater banner, never shown while actively connected to the motorcycle. */
    updateBanner: @Composable () -> Unit = {},
    /** Riding mode has not been tried on a motorcycle yet, so only debug builds lead to it. */
    offersRidingMode: Boolean = BuildConfig.DEBUG,
) {
    val connectedVehicle = state.activeVehicle
    val unknownValue = stringResource(R.string.value_not_available)

    // The rider grants it on the permissions screen or in Android's settings, so coming back to
    // the foreground is the one reliable moment to read it again.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onIntent(DashboardUiIntent.RefreshPermissions)
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                val connectedGreen = MaterialTheme.colorScheme.signalGreen
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = connectedVehicle?.displayName
                                ?: stringResource(R.string.dashboard_title),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(
                                R.string.dashboard_model_connected,
                                connectedVehicle?.toCardUi()?.seriesCode ?: unknownValue
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = connectedGreen,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(
                                    color = connectedGreen.copy(alpha = 0.15f),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.TwoWheeler,
                                contentDescription = null,
                                tint = connectedGreen
                            )
                        }
                    }
                }

                // The rider is normally sent back to the scan screen the moment the link drops,
                // but that navigation only lands while the screen is STARTED: coming back to a
                // backgrounded app shows the dashboard mid-reconnect, and it has to say so.
                SessionProgressBanner(state.sessionState)

                if (state.sessionState !is SabSessionState.Connected) {
                    updateBanner()
                }

                Spacer(modifier = Modifier.height(12.dp))
                rideChip()
                Spacer(modifier = Modifier.height(12.dp))

                if (offersRidingMode) {
                    Button(
                        onClick = { onIntent(DashboardUiIntent.OpenRidingMode) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                        shape = OpenSabShapes.Control
                    ) {
                        Icon(imageVector = Icons.Default.Fullscreen, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.riding_open), style = MaterialTheme.typography.titleMedium)
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }

                // What the cluster is showing right now, and the zones that drive it. The engine
                // owns that state; this only reads it.
                ClusterMirrorCard(
                    state = state.mirrorState,
                    onAction = { functionId, pressedAt ->
                        (state.mirrorState as? MirrorState.Projecting)?.let { page ->
                            onIntent(DashboardUiIntent.MirrorAction(functionId, page.renderToken, pressedAt))
                        }
                    },
                    onCancelAlert = { runId -> onIntent(DashboardUiIntent.CancelCrashAlert(runId)) },
                    onDismissAlert = { runId -> onIntent(DashboardUiIntent.DismissCrashAlert(runId)) },
                    onRequestHandover = { onIntent(DashboardUiIntent.RequestHandover) }
                )

                Spacer(modifier = Modifier.height(12.dp))

                OpenSabCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        OpenSabSectionHeader(
                            title = stringResource(R.string.dashboard_telemetry_title),
                            icon = Icons.Default.Speed,
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // Every value falls back to the not-available marker rather than to a
                        // plausible default, which would be indistinguishable from real telemetry.
                        // The rider-declared cluster is the first thing to check when the
                        // projection looks degraded.
                        InfoRow(
                            label = stringResource(R.string.dashboard_cluster),
                            value = when (connectedVehicle?.toCardUi()?.clusterBadge) {
                                ClusterBadge.COLOR -> stringResource(R.string.vehicle_profile_cluster_color)
                                ClusterBadge.SEGMENT -> stringResource(R.string.vehicle_profile_cluster_segment)
                                else -> unknownValue
                            }
                        )
                        // The DFU firmware lives in `firmwareVersion`; `deviceInfo` is the standard
                        // DIS profile, which nothing reads yet and so is always N/A.
                        InfoRow(
                            label = stringResource(R.string.dashboard_firmware_version),
                            value = connectedVehicle?.firmwareVersion?.versionString ?: unknownValue
                        )
                        InfoRow(
                            label = stringResource(R.string.dashboard_switch_type),
                            value = connectedVehicle?.vehicleInfo?.switchType?.name ?: unknownValue
                        )
                        InfoRow(
                            label = stringResource(R.string.dashboard_destination_id),
                            value = connectedVehicle?.vehicleInfo?.destinationId?.name
                                ?: unknownValue
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OpenSabCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.musicState.metadata.title.ifBlank { stringResource(R.string.dashboard_no_media_playing) },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = state.musicState.metadata.artist.ifBlank { stringResource(R.string.dashboard_ready_to_project_audio) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!state.mediaAccessGranted) {
                                MediaAccessPrompt(
                                    onOpenPermissions = {
                                        onIntent(DashboardUiIntent.OpenPermissions)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = { onIntent(DashboardUiIntent.Disconnect) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = OpenSabShapes.Control,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.50f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Icon(imageVector = Icons.Default.PowerSettingsNew, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.dashboard_disconnect_button))
            }
        }
    }
}

/**
 * Says what the pipeline is doing while the link is not up.
 *
 * `Connecting` names its stage as a [ConnectionStep] rather than a sentence, so the wording of each
 * stage lives in `strings.xml` and not in the service layer.
 */
@Composable
private fun SessionProgressBanner(sessionState: SabSessionState, modifier: Modifier = Modifier) {
    val progressText = when (sessionState) {
        is SabSessionState.Connecting -> stringResource(sessionState.step.labelRes())
        else -> return
    }

    Spacer(modifier = Modifier.height(12.dp))
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = OpenSabShapes.Banner,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.dashboard_connecting_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@StringRes
private fun ConnectionStep.labelRes(): Int = when (this) {
    ConnectionStep.NEGOTIATING_MTU -> R.string.dashboard_step_negotiating_mtu
    ConnectionStep.ESTABLISHING_SECURITY -> R.string.dashboard_step_establishing_security
    ConnectionStep.READING_VEHICLE_IDENTITY -> R.string.dashboard_step_reading_vehicle_identity
    ConnectionStep.ARMING_CHANNELS -> R.string.dashboard_step_arming_channels
    ConnectionStep.RUNNING_ASSIGNMENT -> R.string.dashboard_step_running_assignment
    ConnectionStep.STARTING_ADAPTERS -> R.string.dashboard_step_starting_adapters
    ConnectionStep.WAITING_TO_RETRY -> R.string.dashboard_step_waiting_to_retry
}

/**
 * Says why the music slot is empty. It does not launch the system `Intent` itself: the card
 * explains, the permissions screen asks.
 */
@Composable
private fun MediaAccessPrompt(
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    TextButton(onClick = onOpenPermissions, modifier = modifier) {
        Text(stringResource(R.string.dashboard_open_permissions))
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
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
private fun DashboardLiveScreenPreview(
    @PreviewParameter(DashboardLiveScreenPreviewProvider::class) state: DashboardUiState
) {
    OpenSABTheme {
        DashboardLiveScreen(
            state = state,
            onIntent = {}
        )
    }
}
