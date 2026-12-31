package com.opensab.app.ui.dashboard

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.R
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.riding.RidingMenuScreen
import com.opensab.app.ui.riding.RidingMenuUiIntent
import com.opensab.app.ui.riding.RidingMenuUiState
import com.opensab.app.ui.riding.ridingStageOf
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.SabSessionState

/**
 * The motorcycle while it is connected, which is the menu itself. Over it goes one bar with which
 * motorcycle it is and the way to the options, which take the place of the page while they are open.
 *
 * @param rideLine what the ride log has to say at a glance, or null when it is nothing.
 * @param rideChip the same with its switch, for the options.
 */
@Composable
fun DashboardLiveScreen(
    state: DashboardUiState,
    menu: RidingMenuUiState,
    onIntent: (DashboardUiIntent) -> Unit,
    onMenuIntent: (RidingMenuUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    rideLine: (@Composable () -> Unit)? = null,
    rideChip: @Composable () -> Unit = {},
) {
    // The rider grants it on the permissions screen or in Android's settings, so coming back to
    // the foreground is the one reliable moment to read it again.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onIntent(DashboardUiIntent.RefreshPermissions)
    }

    // What the options have open belongs to the session it was opened on, and gives way to whatever the
    // rider has to deal with first. Hence `remember` and not `rememberSaveable`.
    val projecting = state.mirrorState as? MirrorState.Projecting
    val canOpen = state.sessionState is SabSessionState.Connected && !state.mirrorState.isInterruption && !LocalSosShown.current
    var optionsOpen by remember(state.sessionGeneration, canOpen, projecting?.popUp?.id) { mutableStateOf(false) }

    val recovering = (state.sessionState as? SabSessionState.Connecting)?.takeIf { it.recovering }?.attempt
    val line: (@Composable () -> Unit)? = when {
        recovering != null -> { ->
            ReconnectingLine { onIntent(DashboardUiIntent.StopReconnecting(recovering)) }
        }
        state.sessionState !is SabSessionState.Connected -> null
        !state.mediaAccessGranted -> { ->
            MissingAccessLine(R.string.dashboard_notification_access_missing) { onIntent(DashboardUiIntent.OpenPermissions) }
        }
        state.answeringBlocked -> { ->
            MissingAccessLine(R.string.call_answer_blocked_title) { onIntent(DashboardUiIntent.OpenPermissions) }
        }
        else -> rideLine
    }
    RidingMenuScreen(
        state = menu,
        onIntent = onMenuIntent,
        onRequestHandover = { onIntent(DashboardUiIntent.RequestHandover(state.sessionGeneration)) },
        modifier = modifier,
        title = { DashboardTitle(state) },
        options = { if (canOpen) OptionsButton(optionsOpen, onClick = { optionsOpen = !optionsOpen }) },
        line = line,
        panel = if (!optionsOpen) null else { severalFingers -> DashboardOptions(state, onIntent, rideChip, severalFingers) },
    )
    BackHandler(enabled = optionsOpen) { optionsOpen = false }
}

@Preview(name = "Portrait", widthDp = 412, heightDp = 780)
@Preview(name = "Landscape", widthDp = 812, heightDp = 380)
@Preview(name = "Large font", widthDp = 360, heightDp = 700, fontScale = 2f, locale = "de")
@Composable
private fun DashboardLiveScreenPreview(
    @PreviewParameter(DashboardLiveScreenPreviewProvider::class) state: DashboardUiState
) {
    DashboardLiveScreen(
        state = state,
        menu = RidingMenuUiState(ridingStageOf(state.sessionState, state.mirrorState)),
        onIntent = {},
        onMenuIntent = {},
    )
}
