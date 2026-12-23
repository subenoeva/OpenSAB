package com.opensab.app.ui.dashboard

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.garage.GarageHoldCard
import com.opensab.app.ui.riding.RidingModeAccess
import com.opensab.app.ui.riding.countingFingers
import com.opensab.sab.session.SabSessionState

/**
 * The motorcycle while it is connected: which one, how the link is doing, what it is showing and the
 * way into riding mode, which is where it is driven from.
 */
@Composable
fun DashboardLiveScreen(
    state: DashboardUiState,
    onIntent: (DashboardUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    /** The ride log's chip: it goes on whatever the motorcycle is showing. */
    rideChip: @Composable () -> Unit = {},
    /** Self-updater banner, never shown while actively connected to the motorcycle. */
    updateBanner: @Composable () -> Unit = {},
    offersRidingMode: Boolean = RidingModeAccess.isOffered,
    lastRide: @Composable () -> Unit = {},
) {
    // The rider grants it on the permissions screen or in Android's settings, so coming back to
    // the foreground is the one reliable moment to read it again.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onIntent(DashboardUiIntent.RefreshPermissions)
    }

    val fingers = remember { mutableIntStateOf(0) }
    val garage = @Composable {
        state.garage?.takeIf { state.sessionState is SabSessionState.Connected && !state.mirrorState.isInterruption }?.let { panel ->
            GarageHoldCard(
                panel = panel,
                onChoose = { onIntent(DashboardUiIntent.ChooseGarage(it)) },
                onConfirm = { onIntent(DashboardUiIntent.ConfirmGarage(it)) },
                severalFingers = { fingers.intValue > 1 }
            )
        }
    }

    Surface(
        modifier = modifier.fillMaxSize().countingFingers(fingers),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(Modifier.safeDrawingPadding().padding(16.dp)) {
            val twoColumns = maxWidth >= TwoColumnsFrom && maxWidth > maxHeight
            Row(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (twoColumns) {
                    Stack(Modifier.weight(0.46f)) {
                        About(state, onIntent, rideChip, updateBanner)
                        garage()
                    }
                    Stack(Modifier.weight(0.54f)) { Now(state, onIntent, offersRidingMode); lastRide() }
                } else {
                    Stack(Modifier.weight(1f)) {
                        About(state, onIntent, rideChip, updateBanner)
                        Now(state, onIntent, offersRidingMode)
                        lastRide()
                        garage()
                    }
                }
            }
        }
    }
}

@Composable
private fun Stack(modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** The motorcycle and what is missing around it. */
@Composable
private fun About(
    state: DashboardUiState,
    onIntent: (DashboardUiIntent) -> Unit,
    rideChip: @Composable () -> Unit,
    updateBanner: @Composable () -> Unit
) {
    val connected = state.sessionState is SabSessionState.Connected
    BikeHeroCard(
        vehicle = state.activeVehicle,
        previous = !connected,
        status = sessionStatusOf(state.sessionState, state.mirrorState),
        sessionGeneration = state.sessionGeneration,
        canDisconnect = connected && !state.mirrorState.isInterruption,
        onDisconnect = { onIntent(DashboardUiIntent.Disconnect(state.sessionGeneration)) }
    )
    // Music, calls, messages and directions all come through this access, so what is missing is said
    // once and before all of them.
    if (!state.mediaAccessGranted) {
        PermissionNotice(
            title = stringResource(R.string.dashboard_notification_access_missing),
            body = stringResource(R.string.permission_notification_access_desc),
            action = stringResource(R.string.dashboard_open_permissions),
            onAction = { onIntent(DashboardUiIntent.OpenPermissions) }
        )
    }
    if (!connected) updateBanner()
    rideChip()
}

/** What it is showing, and the way in. */
@Composable
private fun Now(state: DashboardUiState, onIntent: (DashboardUiIntent) -> Unit, offersRidingMode: Boolean) {
    mirrorSummaryOf(state.sessionState, state.mirrorState)?.let {
        MirrorSummaryCard(it, onRequestHandover = { onIntent(DashboardUiIntent.RequestHandover) })
    }
    if (!offersRidingMode) return
    Button(
        onClick = { onIntent(DashboardUiIntent.OpenRidingMode) },
        enabled = state.sessionState is SabSessionState.Connected,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
        shape = OpenSabShapes.Card
    ) {
        Icon(imageVector = Icons.Default.Fullscreen, contentDescription = null)
        Spacer(modifier = Modifier.width(12.dp))
        Text(stringResource(R.string.riding_open), style = MaterialTheme.typography.titleLarge)
    }
}

/** Side by side only with this much to share, after the margins. */
private val TwoColumnsFrom = 680.dp

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Landscape", widthDp = 812, heightDp = 412, showBackground = true)
@Preview(name = "Large font", widthDp = 360, fontScale = 2f, locale = "de", showBackground = true)
@Composable
private fun DashboardLiveScreenPreview(
    @PreviewParameter(DashboardLiveScreenPreviewProvider::class) state: DashboardUiState
) {
    OpenSABTheme {
        DashboardLiveScreen(state = state, onIntent = {})
    }
}
