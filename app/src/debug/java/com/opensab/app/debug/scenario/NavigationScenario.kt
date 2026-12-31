package com.opensab.app.debug.scenario

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.opensab.app.ui.dashboard.DashboardLiveScreen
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
import com.opensab.app.ui.rides.LiveRideChip
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.app.ui.riding.RidingMenuPreviewProvider
import com.opensab.app.ui.riding.RidingMenuViewModel
import com.opensab.app.ui.riding.RidingStage
import com.opensab.app.ui.safety.SosHost
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanUiState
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
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.hasMotorcycle
import com.opensab.sab.session.input.FakeInputDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The motorcycle, the alert and the notice of a saved ride of [NavigationScenarioHost], all scripted. */
class NavigationScenario : ViewModel() {

    /** [SHOW] is the motorcycle confirming the page it shows, and [TAKE_BACK] its own dials coming back. */
    enum class Step { LINK, SHOW, TAKE_BACK, LOSE, SOS, SOS_TEST, CAROUSEL, MUSIC, CALL, LONG_MENU, LONG_MUSIC }

    private val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    val mirror = ProjectionMirror()
    private val sessions = object : SabSessions {
        override val state = session
    }

    /** What the rider chose. Nothing opens by itself until a test says so. */
    val settings = MutableStateFlow(AppSettings(keepScreenOnWhileRiding = false))

    val connected = session.map { it.hasMotorcycle }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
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

    val menuInFront = MutableStateFlow(false)

    val keepsScreenOn = combine(settings, session, menuInFront) { settings, session, menu ->
        ScreenOnPolicy.shouldKeepScreenOn(settings, session, menu)
    }

    internal fun riding() = RidingMenuViewModel(
        sabSessions = sessions,
        projectionMirror = mirror,
        inputDispatcher = FakeInputDispatcher(),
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
            Step.CAROUSEL -> publish { it is MirrorContent.Items }
            Step.MUSIC -> publish { it is MirrorContent.Music }
            Step.CALL -> publish { it is MirrorContent.Call }
            Step.LONG_MENU -> publish(::lengthened) { it is MirrorContent.Items }
            Step.LONG_MUSIC -> publish(::lengthened) { it is MirrorContent.Music }
            Step.SOS -> crash.startCountdown()
            Step.SOS_TEST -> crash.startCountdown(isSimulation = true)
        }
    }

    /** The first page of the previews of the menu with that content. */
    private fun publish(change: (MirrorContent) -> MirrorContent = { it }, content: (MirrorContent) -> Boolean) {
        val example = RidingMenuPreviewProvider().values.mapNotNull { (it.stage as? RidingStage.Live)?.mirror }.first { content(it.page.content) }
        mirror.publishDelivery(mirror.publishPage(example.page.copy(content = change(example.page.content)), example.trail), MirrorDelivery.Confirmed)
    }

    /** With words that fit in no phone. */
    private fun lengthened(content: MirrorContent): MirrorContent = when (content) {
        is MirrorContent.Music -> content.copy(title = LONG_SONG, artist = LONG_ARTIST, album = "En directo")
        is MirrorContent.Items -> content.copy(
            entries = content.entries.mapIndexed { index, entry ->
                if (index == content.selectedIndex) entry.copy(title = "Música", lines = listOf(LONG_SONG, LONG_ARTIST)) else entry.copy(title = LONG_ENTRIES[index])
            },
        )
        else -> content
    }

    private companion object {
        const val LONG_SONG = "La carretera que sube al puerto cuando ya no queda nadie (versión acústica)"
        const val LONG_ARTIST = "Los Hermanos de la Curva Cerrada y la Orquesta del Valle"
        val LONG_ENTRIES = listOf(
            "Tiempo en Santiago de Compostela", "Navegación", "Teléfono", "Mensajes sin leer de los contactos favoritos", "Música", "Volumen",
        )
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
 * The navigator, the tabs, the menu and the crash alert of the app. The rides are only names, and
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
        val navigator = rememberAppNavigator(AppRoute.Scan, scenario.connected.collectAsState(), exit = exit)
        val menuInFront = navigator.isMenuInFront
        DisposableEffect(menuInFront) {
            scenario.menuInFront.value = menuInFront
            onDispose { scenario.menuInFront.value = false }
        }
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

private val LIVE_RIDE = LiveRide("live", 0L, 42_300.0, LiveRideStatus.RECORDING)

private val LAST_RIDE = LastRide(RidesPreviewData.ride("last", daysAgo = 0, km = 84.2, title = "Over the pass"), RideDistanceUnit.KILOMETERS)

private fun screens(scenario: NavigationScenario, navigator: AppNavigator): (AppRoute) -> NavEntry<AppRoute> = entryProvider {
    entry<AppRoute.Scan> { VehicleScanScreen(VehicleScanUiState(), onIntent = {}, lastRide = { LastRideCard(LAST_RIDE, navigator::openLastRide) }) }
    entry<AppRoute.Dashboard> {
        val menu = viewModel { scenario.riding() }
        val state by menu.uiState.collectAsStateWithLifecycle()
        val mirror by scenario.mirror.state.collectAsStateWithLifecycle()
        DashboardLiveScreen(
            state = DashboardUiState(
                sessionState = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1),
                activeVehicle = PreviewMockData.sampleVehicle1,
                mirrorState = mirror,
            ),
            menu = state,
            onIntent = {},
            onMenuIntent = menu::sendIntent,
            rideLine = { LiveRideChip(LIVE_RIDE, RideDistanceUnit.KILOMETERS, nowMillis = 4_320_000) },
        )
    }
    entry<AppRoute.Rides> { Named("Every ride", "Open first") { navigator.dispatch(TabAction.Push(AppRoute.RideDetail("first"))) } }
    entry<AppRoute.RideDetail> { route ->
        Named("Ride ${route.rideId}", "Leave ${route.rideId}") { navigator.dispatch(TabAction.Close(route)) }
    }
    entry<AppRoute.Settings> {
        Column {
            Named("Every setting", "Permissions") { navigator.dispatch(TabAction.Push(AppRoute.Permissions)) }
            Button(navigator::openSetup) { Text("Assistant") }
        }
    }
    entry<AppRoute.Setup> { route -> Named("The assistant", "Leave it") { navigator.dispatch(TabAction.Close(route)) } }
    entry<AppRoute.Maintenance> { route -> Named("The maintenance", "Leave it") { navigator.dispatch(TabAction.Close(route)) } }
    entry<AppRoute.Permissions> { route -> Named("The permissions", "Leave them") { navigator.dispatch(TabAction.Close(route)) } }
}

@Composable
private fun Named(name: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxWidth().safeDrawingPadding()) {
        Text(name)
        Button(onAction) { Text(action) }
    }
}
