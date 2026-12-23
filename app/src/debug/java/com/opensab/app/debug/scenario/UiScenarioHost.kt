package com.opensab.app.debug.scenario

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opensab.app.ui.dashboard.DashboardLiveScreen
import com.opensab.app.ui.dashboard.DashboardUiIntent
import com.opensab.app.ui.dashboard.DashboardUiState
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.riding.RidingModeUiState
import com.opensab.app.ui.riding.RidingStage
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.ble.MockBleScanner
import kotlinx.coroutines.Dispatchers

/** A screen in a known state. [id] is the `screen` extra of `DebugGalleryActivity`. */
enum class UiScenario(val id: String, internal val bluetoothGranted: Boolean) {
    SCAN_NO_PERMISSION("scan_no_permission", bluetoothGranted = false),

    /** One motorcycle in range that this phone has never paired with. */
    SCAN_TEST_DEVICE("scan_test_device", bluetoothGranted = true),

    /** Connected, with the cluster on its own screen and nothing to read music or calls with. */
    DASHBOARD_NO_NOTIFICATION_ACCESS("dashboard_no_notification_access", bluetoothGranted = true);

    companion object {
        fun byId(id: String): UiScenario? = entries.find { it.id == id }
    }
}

/**
 * Runs [scenario] on the real screen with every source faked: no radio, no service, no stored data.
 * The scan runs its real ViewModel too, and its state survives a rotation, as it does in the app.
 * The dashboard is drawn from a fixed state, and the last event is the last intent it sent.
 *
 * The host navigates nowhere. The last event the ViewModel sent is the content description of the
 * root node, for a test or an accessibility client to read without changing what is drawn.
 */
@Composable
fun UiScenarioHost(
    scenario: UiScenario,
    session: UiScenarioSession = viewModel { SessionHolder() }.session,
) {
    if (scenario == UiScenario.DASHBOARD_NO_NOTIFICATION_ACCESS) {
        DashboardScenario()
        return
    }
    val scan = viewModel(key = scenario.id) { scanViewModel(scenario, session) }
    val state by scan.uiState.collectAsStateWithLifecycle()
    var lastEvent by rememberSaveable { mutableStateOf("none") }
    LaunchedEffect(scan) { scan.uiEvents.collect { lastEvent = it.toString() } }

    Box(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = lastEventDescription(lastEvent) }
    ) {
        VehicleScanScreen(state = state, onIntent = scan::sendIntent)
    }
}

@Composable
private fun DashboardScenario() {
    var lastEvent by rememberSaveable { mutableStateOf("none") }
    Box(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = lastEventDescription(lastEvent) }
    ) {
        DashboardLiveScreen(
            state = DashboardUiState(
                sessionState = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1),
                activeVehicle = PreviewMockData.sampleVehicle1,
                mirrorState = MirrorState.ClusterOwnsScreen(),
                mediaAccessGranted = false,
            ),
            menu = RidingModeUiState(RidingStage.DashKeepsScreen(overdue = false)),
            onMenuIntent = { lastEvent = it.toString() },
            // Coming to the foreground reads the permissions again, and nobody touched anything.
            onIntent = { if (it != DashboardUiIntent.RefreshPermissions) lastEvent = it.toString() },
        )
    }
}

internal fun lastEventDescription(event: String) = "Last event: $event"

/** Keeps the session across the Activity a rotation recreates. */
private class SessionHolder : ViewModel() {
    val session = UiScenarioSession(Dispatchers.Main.immediate)
}

internal fun scanViewModel(scenario: UiScenario, session: UiScenarioSession) = VehicleScanViewModel(
    bleScanner = MockBleScanner().apply {
        if (scenario == UiScenario.SCAN_TEST_DEVICE) {
            emitDiscoveredDevice(PreviewMockData.sampleScannedDevices.first())
        }
    },
    vehicleRepository = session.vehicles,
    sabSessions = session,
    sessionLauncher = session,
    permissionEntries = PermissionCatalog.entriesFor(sdkInt = 36),
    permissionStatusReader = object : PermissionStatusReader {
        override fun statusOf(entry: PermissionEntry) =
            if (scenario.bluetoothGranted) PermissionStatus.GRANTED else PermissionStatus.DENIED
    },
)
