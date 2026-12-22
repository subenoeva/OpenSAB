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
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.sab.session.ble.MockBleScanner
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import kotlinx.coroutines.Dispatchers

/** A screen in a known state. [id] is the `screen` extra of `DebugGalleryActivity`. */
enum class UiScenario(val id: String, internal val bluetoothGranted: Boolean) {
    SCAN_NO_PERMISSION("scan_no_permission", bluetoothGranted = false),

    /** One motorcycle in range that this phone has never paired with. */
    SCAN_TEST_DEVICE("scan_test_device", bluetoothGranted = true);

    companion object {
        fun byId(id: String): UiScenario? = entries.find { it.id == id }
    }
}

/**
 * Runs [scenario] on the real screen and ViewModel with every source faked: no radio, no service,
 * no stored data. The state survives a rotation, as it does in the app.
 *
 * The host navigates nowhere. The last event the ViewModel sent is the content description of the
 * root node, for a test or an accessibility client to read without changing what is drawn.
 */
@Composable
fun UiScenarioHost(
    scenario: UiScenario,
    session: UiScenarioSession = viewModel { SessionHolder() }.session,
) {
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

internal fun lastEventDescription(event: String) = "Last event: $event"

/** Keeps the session across the Activity a rotation recreates. */
private class SessionHolder : ViewModel() {
    val session = UiScenarioSession(Dispatchers.Main.immediate)
}

private fun scanViewModel(scenario: UiScenario, session: UiScenarioSession) = VehicleScanViewModel(
    bleScanner = MockBleScanner().apply {
        if (scenario == UiScenario.SCAN_TEST_DEVICE) {
            emitDiscoveredDevice(PreviewMockData.sampleScannedDevices.first())
        }
    },
    vehicleRepository = InMemoryVehicleRepository(),
    sabSessions = session,
    sessionLauncher = session,
    permissionEntries = PermissionCatalog.entriesFor(sdkInt = 36),
    permissionStatusReader = object : PermissionStatusReader {
        override fun statusOf(entry: PermissionEntry) =
            if (scenario.bluetoothGranted) PermissionStatus.GRANTED else PermissionStatus.DENIED
    },
)
