package com.opensab.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.rides.rememberPreciseLocationPrompt
import com.opensab.domain.nav.route.RouteFollowState
import com.opensab.domain.nav.route.RoutePhase
import com.opensab.domain.nav.route.RouteStatus

/** The GPX follower in Settings, with its own state: the settings screen knows nothing about it. */
@Composable
internal fun GpxRouteRoute(viewModel: GpxRouteViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val location = rememberPreciseLocationPrompt(rideLogOn = state.route.phase != RoutePhase.NONE)
    // Any type: most file apps do not know what a .gpx is and would grey it out.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.sendIntent(GpxRouteUiIntent.Load(uri.toString()))
    }
    GpxRouteSection(
        state = state,
        locationNeed = location.need,
        onPick = { picker.launch(arrayOf("*/*")) },
        onFollowAgain = { viewModel.sendIntent(GpxRouteUiIntent.FollowAgain) },
        onClear = { viewModel.sendIntent(GpxRouteUiIntent.Clear) },
        onFixLocation = location.act,
    )
}

@Composable
internal fun GpxRouteSection(
    state: GpxRouteUiState,
    locationNeed: PreciseLocationNeed,
    onPick: () -> Unit,
    onFollowAgain: () -> Unit,
    onClear: () -> Unit,
    onFixLocation: () -> Unit,
) {
    val chosen = state.route.phase != RoutePhase.NONE
    SettingsCategory(title = stringResource(R.string.gpx_route_title), icon = Icons.Default.Route) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chosen) {
                Text(
                    state.route.routeName ?: stringResource(R.string.gpx_route_unnamed),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                status(state.route, locationNeed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.problem?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (chosen && locationNeed != PreciseLocationNeed.NONE) {
                    FilledTonalButton(onClick = onFixLocation) {
                        Text(
                            stringResource(
                                if (locationNeed == PreciseLocationNeed.OPEN_SETTINGS) R.string.rides_precise_open_settings
                                else R.string.rides_precise_allow
                            )
                        )
                    }
                }
                if (state.route.phase == RoutePhase.FINISHED) {
                    FilledTonalButton(onClick = onFollowAgain) { Text(stringResource(R.string.gpx_route_again)) }
                }
                OutlinedButton(onClick = onPick, enabled = !state.loading) {
                    Text(
                        stringResource(
                            when {
                                state.loading -> R.string.gpx_route_loading
                                chosen -> R.string.gpx_route_replace
                                else -> R.string.gpx_route_pick
                            }
                        )
                    )
                }
                if (chosen) {
                    TextButton(onClick = onClear) {
                        Text(stringResource(if (state.route.phase == RoutePhase.FINISHED) R.string.gpx_route_remove else R.string.gpx_route_clear))
                    }
                }
            }
        }
    }
}

@Composable
private fun status(route: RouteFollowState, need: PreciseLocationNeed): String = stringResource(
    when {
        route.phase == RoutePhase.NONE -> R.string.gpx_route_desc
        route.phase == RoutePhase.FINISHED -> R.string.gpx_route_finished
        need == PreciseLocationNeed.OPEN_SETTINGS -> R.string.gpx_route_permission_settings
        need != PreciseLocationNeed.NONE -> R.string.gpx_route_permission
        else -> when (route.phase) {
            RoutePhase.NONE -> R.string.gpx_route_desc
            RoutePhase.WAITING_FOR_BIKE -> R.string.gpx_route_waiting_bike
            RoutePhase.LOCATION_NEEDS_APP -> R.string.gpx_route_needs_app
            RoutePhase.GNSS_OFF -> R.string.gpx_route_gps_off
            RoutePhase.SEARCHING_GPS -> R.string.gpx_route_searching
            RoutePhase.FINISHED -> R.string.gpx_route_finished
            RoutePhase.FOLLOWING -> when (route.guidance?.status) {
                RouteStatus.APPROACHING -> R.string.gpx_route_approaching
                RouteStatus.OFF_ROUTE -> R.string.gpx_route_off
                RouteStatus.WRONG_WAY -> R.string.gpx_route_wrong_way
                else -> R.string.gpx_route_following
            }
        }
    }
)

@Preview
@Composable
private fun GpxRouteSectionPreview() {
    OpenSABTheme {
        GpxRouteSection(
            state = GpxRouteUiState(RouteFollowState(RoutePhase.WAITING_FOR_BIKE, "Sunday loop")),
            locationNeed = PreciseLocationNeed.ASK,
            onPick = {},
            onFollowAgain = {},
            onClear = {},
            onFixLocation = {},
        )
    }
}
