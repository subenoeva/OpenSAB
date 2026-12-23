package com.opensab.app.debug.scenario

import android.os.SystemClock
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
import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.dashboard.DashboardLiveScreen
import com.opensab.app.ui.dashboard.DashboardViewModel
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.safety.SosHost
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.ble.MockBleScanner
import com.opensab.sab.session.projection.PopUpPriority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * From an empty scan to a page on the cluster and back, on the real screens and their real ViewModels
 * with every source faked: no radio, no service, no stored data and no message that leaves the phone.
 *
 * It stands still until [perform] is told what the motorcycle or the phone does next. The rider's part
 * is done on the screen.
 */
class MotoJourney : ViewModel() {

    enum class Step {
        /** A motorcycle comes into range. */
        FIND,

        /** The attempt gets through the stage it is at, breaks there, or gets through all of them. */
        ADVANCE, FAIL, CONNECT,

        /** What the cluster answers when it is asked for its screen, or does without being asked. */
        CONFIRM, REJECT, OVERDUE, TAKE_BACK,

        /** What becomes of the page that is up. */
        UNCONFIRMED, REFUSED, TIMED_OUT,

        CALL, CALL_OVER, SOS, SOS_TEST,

        /** The rider grants the notification access in the system settings. */
        GRANT_ACCESS
    }

    private val session = UiScenarioSession(
        Dispatchers.Main.immediate,
        alertOngoing = { crash.state.value !is CrashAlertState.Idle },
    )
    internal val link: StateFlow<SabSessionState> get() = session.state

    private val scanner = MockBleScanner()
    private val mirror = ProjectionMirror()
    private var accessGranted = false

    private val permissions = object : PermissionStatusReader {
        override fun statusOf(entry: PermissionEntry) =
            if (accessGranted || entry.id != PermissionId.NOTIFICATION_ACCESS) {
                PermissionStatus.GRANTED
            } else {
                PermissionStatus.DENIED
            }
    }

    internal val crash = CrashAlertController(
        alertScope = viewModelScope,
        smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String) = true
        },
        cuePlayer = NoCuePlayer,
        currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 60) },
        clockMillis = SystemClock::elapsedRealtime,
        postSosCooldownMillis = 0,
    )

    internal val scan = VehicleScanViewModel(
        bleScanner = scanner,
        vehicleRepository = session.vehicles,
        sabSessions = session,
        sessionLauncher = session,
        permissionEntries = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader = permissions,
    )

    internal val dashboard = DashboardViewModel(
        handoverCoordinator = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> {
                mirror.markHandoverRequested()
                return Result.success(Unit)
            }
        },
        sabSessions = session,
        sessionLauncher = session,
        projectionMirror = mirror,
        crashAlertController = crash,
        permissionEntries = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader = permissions,
    )

    init {
        viewModelScope.launch {
            session.state.collect {
                if (it is SabSessionState.Connected) mirror.publishClusterOwnsScreen() else mirror.clear()
            }
        }
    }

    fun perform(step: Step) {
        when (step) {
            Step.FIND -> scanner.emitDiscoveredDevice(PreviewMockData.sampleScannedDevices.first())
            Step.ADVANCE -> session.advance()
            Step.FAIL -> session.fail(IOException("scripted"))
            Step.CONNECT -> viewModelScope.launch {
                while (session.state.value !is SabSessionState.Connected) {
                    session.advance()
                    delay(STAGE_MILLIS)
                }
            }
            Step.CONFIRM -> showMusic(MirrorDelivery.Confirmed)
            Step.REJECT -> mirror.publishHandoverDenied()
            Step.OVERDUE -> mirror.publishGrantOverdue()
            Step.TAKE_BACK -> mirror.publishClusterOwnsScreen()
            Step.UNCONFIRMED -> showMusic(MirrorDelivery.HandoverUnconfirmed)
            Step.REFUSED -> showMusic(MirrorDelivery.Rejected(status = 2, errorPosition = 7))
            Step.TIMED_OUT -> showMusic(MirrorDelivery.TimedOut)
            Step.CALL -> mirror.publishPopUp(MirrorPopUp("call", "Alice", PopUpPriority.INCOMING_CALL, emptyList()))
            Step.CALL_OVER -> mirror.publishPopUp(null)
            Step.SOS -> crash.startCountdown()
            Step.SOS_TEST -> crash.startCountdown(isSimulation = true)
            Step.GRANT_ACCESS -> accessGranted = true
        }
    }

    private fun showMusic(delivery: MirrorDelivery) {
        val page = MirrorPage(
            pageName = "MusicPage",
            title = "Music",
            lines = listOf("Highway to Hell", "AC/DC"),
            accent = ColorId.ORANGE,
            actions = emptyList(),
            content = MirrorContent.Music("Highway to Hell", "AC/DC", album = null, playing = true),
        )
        val token = mirror.publishPage(page, listOf("RootMenu", "MusicPage"))
        mirror.publishIndicators(setOf(ActiveIndicator.MUSIC))
        mirror.publishDelivery(token, delivery)
    }

    private companion object {
        const val STAGE_MILLIS = 100L
    }
}

/** Which of the two screens is up follows the session; events are only told, as in [UiScenarioHost]. */
@Composable
fun MotoJourneyHost(journey: MotoJourney) {
    var lastEvent by rememberSaveable { mutableStateOf("none") }
    LaunchedEffect(journey) {
        launch { journey.scan.uiEvents.collect { lastEvent = it.toString() } }
        launch { journey.dashboard.uiEvents.collect { lastEvent = it.toString() } }
    }
    val link by journey.link.collectAsStateWithLifecycle()
    val scan by journey.scan.uiState.collectAsStateWithLifecycle()
    val dashboard by journey.dashboard.uiState.collectAsStateWithLifecycle()
    val alert by journey.crash.alert.collectAsStateWithLifecycle()

    SosHost(
        alert = alert,
        handlebarHeard = false,
        onCancel = { runId, isSimulation -> journey.crash.cancelIfCurrent(runId, simulationOnly = isSimulation) },
        onDismiss = { runId -> journey.crash.dismissIfCurrent(runId) },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = lastEventDescription(lastEvent) }
        ) {
            if (link is SabSessionState.Connected) {
                DashboardLiveScreen(state = dashboard, onIntent = journey.dashboard::sendIntent)
            } else {
                VehicleScanScreen(state = scan, onIntent = journey.scan::sendIntent)
            }
        }
    }
}
