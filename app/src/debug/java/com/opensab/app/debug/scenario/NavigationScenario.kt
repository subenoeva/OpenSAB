package com.opensab.app.debug.scenario

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import com.opensab.app.ui.ScreenOnPolicy
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.app.ui.dashboard.DashboardLiveScreen
import com.opensab.app.ui.dashboard.DashboardUiIntent
import com.opensab.app.ui.dashboard.DashboardUiState
import com.opensab.app.ui.garage.GarageTouch
import com.opensab.app.ui.navigation.AppNavigator
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.navigation.OutsideInbox
import com.opensab.app.ui.navigation.OutsideRequest
import com.opensab.app.ui.navigation.OutsideRequests
import com.opensab.app.ui.navigation.TabAction
import com.opensab.app.ui.navigation.TabBadges
import com.opensab.app.ui.navigation.TabsDisplay
import com.opensab.app.ui.navigation.rememberAppNavigator
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.rides.LastRide
import com.opensab.app.ui.rides.LastRideCard
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.rides.PreciseLocationNotice
import com.opensab.app.ui.rides.RidesPreviewData
import com.opensab.app.ui.riding.RidingCoordinator
import com.opensab.app.ui.riding.RidingModeScreen
import com.opensab.app.ui.riding.RidingModeUiEvent
import com.opensab.app.ui.riding.RidingModeViewModel
import com.opensab.app.ui.riding.RidingPresence
import com.opensab.app.ui.safety.SosHost
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanUiState
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.FakeInputDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The motorcycle, the alert and the notice of a saved ride of [NavigationScenarioHost], all scripted. */
class NavigationScenario : ViewModel() {

    /** [SHOW] is the motorcycle confirming the page it shows, and [TAKE_BACK] its own dials coming back. */
    enum class Step { LINK, SHOW, TAKE_BACK, LOSE, SOS, SOS_TEST }

    private val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    private val mirror = ProjectionMirror()
    private val sessions = object : SabSessions {
        override val state = session
    }

    /** What the rider chose. Nothing opens by itself until a test says so. */
    val settings = MutableStateFlow(AppSettings(keepScreenOnWhileRiding = false))

    val connected = session.map { it is SabSessionState.Connected }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val inbox = OutsideInbox()

    /** Whether the rider still has to be told about precise location, which the app remembers for good. */
    val preciseNoticeDue = MutableStateFlow(false)

    /** What the notice of each of [requests] does, one after the other. */
    fun ask(vararg requests: OutsideRequest) = requests.forEach(inbox::ask)

    /** The real controller. The message goes nowhere. */
    val crash = CrashAlertController(
        alertScope = viewModelScope,
        smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String) = true
        },
        cuePlayer = NoCuePlayer,
        currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "000", countdownSeconds = 60) },
        clockMillis = SystemClock::elapsedRealtime,
        postSosCooldownMillis = 0,
    )

    /** Never opened, so it sends nothing. */
    private val gate = GarageExecutionGate(
        webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
        secretStore = InMemoryGarageSecretStore(),
        cuePlayer = NoCuePlayer,
        isStillValid = { _, _ -> false },
    )

    /** The real one, which here lives as long as the scenario. */
    val coordinator = RidingCoordinator(
        sessions,
        mirror,
        object : SettingsRepository {
            override val settingsFlow = settings
            override suspend fun getSettings() = settings.value
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settings.update(transform)
            override suspend fun resetToDefaults() = Unit
        },
        crash,
    )

    val keepsScreenOn = combine(settings, session, coordinator.isRidingVisible) { settings, session, riding ->
        ScreenOnPolicy.shouldKeepScreenOn(settings, session, riding, ridingOffered = true)
    }

    init {
        viewModelScope.launch { coordinator.run() }
    }

    internal fun riding() = RidingModeViewModel(
        sabSessions = sessions,
        projectionMirror = mirror,
        inputDispatcher = FakeInputDispatcher(),
        crashAlertController = crash,
        handoverCoordinator = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> = Result.success(Unit)
        },
        garage = GarageTouch(gate, MutableStateFlow(emptyList()), crash.state, MutableStateFlow(null)),
    )

    fun perform(step: Step) {
        when (step) {
            Step.LINK -> {
                session.value = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)
                mirror.publishPage(ROOT, listOf(ROOT.pageName))
            }
            Step.SHOW -> mirror.publishDelivery(mirror.publishPage(ROOT, listOf(ROOT.pageName)), MirrorDelivery.Confirmed)
            Step.TAKE_BACK -> mirror.publishClusterOwnsScreen()
            Step.LOSE -> {
                session.value = SabSessionState.Disconnected
                mirror.clear()
            }
            Step.SOS -> crash.startCountdown()
            Step.SOS_TEST -> crash.startCountdown(isSimulation = true)
        }
    }

    private companion object {
        val ROOT = MirrorPage(
            pageName = "RootMenu",
            title = "Menu",
            lines = emptyList(),
            accent = ColorId.BLUE,
            actions = listOf(MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)),
            content = MirrorContent.Items(listOf("Music", "Weather", "Calls").map { MirrorItem(it, accent = ColorId.BLUE, subject = it) }, 0),
        )
    }
}

/**
 * The navigator, the tabs, riding mode and the crash alert of the app. The rides are only names, and
 * the scan and the dashboard are drawn from a fixed state.
 */
@Composable
fun NavigationScenarioHost(scenario: NavigationScenario, exit: () -> Unit) {
    val alert by scenario.crash.alert.collectAsStateWithLifecycle()
    SosHost(
        alert = alert,
        handlebarHeard = false,
        onCancel = { runId, isSimulation -> scenario.crash.cancelIfCurrent(runId, simulationOnly = isSimulation) },
        onDismiss = { runId -> scenario.crash.dismissIfCurrent(runId) },
    ) {
        val navigator = rememberAppNavigator(AppRoute.Scan, scenario.connected.collectAsState(), exit)
        RidingPresence(scenario.coordinator, navigator, scenario.inbox)
        val noticeDue by scenario.preciseNoticeDue.collectAsState()
        OutsideRequests(navigator, scenario.inbox, showUpdate = {}) {
            if (!noticeDue) return@OutsideRequests
            fun done() {
                scenario.preciseNoticeDue.value = false
            }
            PreciseLocationNotice(PreciseLocationNeed.UPGRADE, onAct = ::done, onDismiss = ::done)
        }
        TabsDisplay(navigator, TabBadges(linked = false, recording = false), screens(scenario, navigator), Modifier.fillMaxSize())
    }
}

private val LAST_RIDE = LastRide(RidesPreviewData.ride("last", daysAgo = 0, km = 84.2, title = "Over the pass"), RideDistanceUnit.KILOMETERS)

private fun screens(scenario: NavigationScenario, navigator: AppNavigator): (AppRoute) -> NavEntry<AppRoute> = entryProvider {
    entry<AppRoute.Scan> { VehicleScanScreen(VehicleScanUiState(), onIntent = {}, lastRide = { LastRideCard(LAST_RIDE, navigator::openLastRide) }) }
    entry<AppRoute.Dashboard> {
        DashboardLiveScreen(
            state = DashboardUiState(
                sessionState = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1),
                activeVehicle = PreviewMockData.sampleVehicle1,
            ),
            onIntent = { if (it == DashboardUiIntent.OpenRidingMode) navigator.openRiding() },
            lastRide = { LastRideCard(LAST_RIDE, navigator::openLastRide) },
        )
    }
    entry<AppRoute.RidingMode> {
        val riding = viewModel { scenario.riding() }
        val state by riding.uiState.collectAsStateWithLifecycle()
        ObserveAsEvents(riding.uiEvents) { event ->
            when (event) {
                RidingModeUiEvent.Close -> navigator.dispatch(TabAction.Close(AppRoute.RidingMode))
            }
        }
        RidingModeScreen(state, riding::sendIntent, Modifier.fillMaxSize())
    }
    entry<AppRoute.Rides> { Named("Every ride", "Open first") { navigator.dispatch(TabAction.Push(AppRoute.RideDetail("first"))) } }
    entry<AppRoute.RideDetail> { route ->
        Named("Ride ${route.rideId}", "Leave ${route.rideId}") { navigator.dispatch(TabAction.Close(route)) }
    }
    entry<AppRoute.Settings> { Named("Every setting", "Permissions") { navigator.dispatch(TabAction.Push(AppRoute.Permissions())) } }
    entry<AppRoute.Maintenance> { route -> Named("The maintenance", "Leave it") { navigator.dispatch(TabAction.Close(route)) } }
    entry<AppRoute.Permissions> { route -> Named("The permissions", "Leave them") { navigator.dispatch(TabAction.Close(route)) } }
}

@Composable
private fun Named(name: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Text(name)
        Button(onAction) { Text(action) }
    }
}
