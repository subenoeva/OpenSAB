package com.opensab.app.ui.dashboard

import android.content.res.Configuration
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
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.common.toCardUi
import com.opensab.app.ui.dashboard.mirror.ClusterMirrorCard
import com.opensab.cluster.mirror.MirrorState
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

                // Music, calls, messages and directions all come through this access, so what is
                // missing is said once and before all of them.
                if (!state.mediaAccessGranted) {
                    Spacer(modifier = Modifier.height(12.dp))
                    PermissionNotice(
                        title = stringResource(R.string.dashboard_notification_access_missing),
                        body = stringResource(R.string.permission_notification_access_desc),
                        action = stringResource(R.string.dashboard_open_permissions),
                        onAction = { onIntent(DashboardUiIntent.OpenPermissions) }
                    )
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
                    onRequestHandover = { onIntent(DashboardUiIntent.RequestHandover) }
                )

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
 * `Connecting` names its stage as a [com.opensab.sab.session.ConnectionStep] rather than a sentence, so the wording of each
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
