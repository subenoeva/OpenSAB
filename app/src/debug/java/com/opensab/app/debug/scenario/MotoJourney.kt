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
import com.opensab.app.ui.dashboard.DashboardUiEvent
import com.opensab.app.ui.dashboard.DashboardViewModel
import com.opensab.app.ui.garage.GarageTouch
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.riding.RidingModeScreen
import com.opensab.app.ui.riding.RidingModeViewModel
import com.opensab.app.ui.safety.SosHost
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GarageMenuPageProvider
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.ble.MockBleScanner
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.PopUpPriority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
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

        /** What the rider has set up to open, and what the server says from then on. Nothing leaves the phone. */
        ONE_DOOR, TWO_DOORS, SERVER_REFUSES, SERVER_SILENT,

        /** The rider opens the garage page of the menu on the cluster. */
        GARAGE_PAGE,

        /** The rider grants the notification access in the system settings. */
        GRANT_ACCESS
    }

    private val doors = MutableStateFlow(emptyList<GarageAction>())
    private var answer: GarageTriggerResult = GarageTriggerResult.Success(200)

    /** How many requests would have gone out. */
    val garageRequests = MutableStateFlow(0)

    private val gate = GarageExecutionGate(
        webhookClient = { _, _ ->
            garageRequests.value++
            delay(SERVER_MILLIS)
            answer
        },
        secretStore = InMemoryGarageSecretStore(),
        cuePlayer = NoCuePlayer,
        isStillValid = { _, action -> action in doors.value },
        clockMillis = SystemClock::elapsedRealtime,
    )

    private val session = UiScenarioSession(
        Dispatchers.Main.immediate,
        alertOngoing = { crash.state.value !is CrashAlertState.Idle },
    )
    internal val link: StateFlow<SabSessionState> get() = session.state

    private val scanner = MockBleScanner()
    private val mirror = ProjectionMirror()
    private var accessGranted = false
    private var page: Job? = null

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
        garage = GarageTouch(gate, doors, crash.state, MutableStateFlow(null)),
    )

    internal val riding = RidingModeViewModel(
        sabSessions = session,
        projectionMirror = mirror,
        inputDispatcher = FakeInputDispatcher(),
        crashAlertController = crash,
        handoverCoordinator = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> = Result.success(Unit)
        },
        garage = GarageTouch(gate, doors, crash.state, MutableStateFlow(null)),
    )

    init {
        viewModelScope.launch {
            session.state.collect {
                if (it is SabSessionState.Connected) mirror.publishClusterOwnsScreen() else mirror.clear()
                if (it is SabSessionState.Connected) gate.open(viewModelScope) else gate.close()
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
            Step.ONE_DOOR -> doors.value = listOf(DOOR)
            Step.TWO_DOORS -> doors.value = listOf(DOOR, DOOR.copy(id = "street", name = "Street gate"))
            Step.SERVER_REFUSES -> answer = GarageTriggerResult.Failure(GarageFailureReason.HTTP_STATUS)
            Step.SERVER_SILENT -> answer = GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST)
            Step.GARAGE_PAGE -> showGarage()
            Step.GRANT_ACCESS -> accessGranted = true
        }
    }

    /** Like the engine, it draws the page again when what it has on offer changes. */
    private fun showGarage() {
        page?.cancel()
        page = viewModelScope.launch {
            val garage = GarageMenuPageProvider(
                actions = doors,
                shown = gate.shownOn(GarageRoute.MENU),
                present = { gate.present(GarageRoute.MENU, it) },
                withdraw = { gate.withdraw(it) },
                submit = { gate.submit(it) },
                copy = { it.name },
            )
            merge(flowOf(Unit), garage.invalidations).collect {
                garage.render(requestId = 1)
                mirror.publishPage(garage.mirror(), listOf("RootMenu", garage.name))
            }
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
        const val SERVER_MILLIS = 400L
        val DOOR = GarageAction("door", "Garage door", "https://door.invalid/", geofence = GarageGeofence(0.0, 0.0))
    }
}

/** Which of the two screens is up follows the session; events are only told, as in [UiScenarioHost]. */
@Composable
fun MotoJourneyHost(journey: MotoJourney) {
    var lastEvent by rememberSaveable { mutableStateOf("none") }
    var riding by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(journey) {
        launch { journey.scan.uiEvents.collect { lastEvent = it.toString() } }
        launch { journey.riding.uiEvents.collect { riding = false } }
        launch { journey.dashboard.uiEvents.collect {
                lastEvent = it.toString()
                if (it == DashboardUiEvent.NavigateToRidingMode) riding = true
            } }
    }
    val link by journey.link.collectAsStateWithLifecycle()
    val scan by journey.scan.uiState.collectAsStateWithLifecycle()
    val dashboard by journey.dashboard.uiState.collectAsStateWithLifecycle()
    val requests by journey.garageRequests.collectAsStateWithLifecycle()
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
                .semantics { contentDescription = listOfNotNull(lastEventDescription(lastEvent), "Garage requests: $requests".takeIf { requests > 0 }).joinToString() }
        ) {
            if (link is SabSessionState.Connected && riding) {
                val state by journey.riding.uiState.collectAsStateWithLifecycle()
                RidingModeScreen(state = state, onIntent = journey.riding::sendIntent)
            } else if (link is SabSessionState.Connected) {
                DashboardLiveScreen(state = dashboard, onIntent = journey.dashboard::sendIntent)
            } else {
                VehicleScanScreen(state = scan, onIntent = journey.scan::sendIntent)
            }
        }
    }
}
