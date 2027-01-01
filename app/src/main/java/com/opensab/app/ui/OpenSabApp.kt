package com.opensab.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.opensab.app.source.garage.AndroidLocalNetworkAccess
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.ui.navigation.AppNavigator
import com.opensab.app.ui.navigation.MainTabsViewModel
import com.opensab.app.ui.navigation.OnceOutOfSetup
import com.opensab.app.ui.navigation.OutsideInbox
import com.opensab.app.ui.navigation.OutsideRequests
import com.opensab.app.ui.navigation.TabAction
import com.opensab.app.ui.navigation.TabsDisplay
import com.opensab.app.ui.navigation.rememberAppNavigator
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.opensab.app.R
import com.opensab.app.ui.common.ConnectionProblemEvent
import com.opensab.app.ui.common.ConnectionProblemViewModel
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.app.ui.common.openBluetoothSettings
import com.opensab.app.ui.dashboard.DashboardLiveScreen
import com.opensab.app.ui.dashboard.DashboardUiEvent
import com.opensab.app.ui.dashboard.DashboardViewModel
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.permissions.PermissionsRoute
import com.opensab.app.ui.backup.BackupRoute
import com.opensab.app.ui.rides.LastRideCard
import com.opensab.app.ui.rides.RideChip
import com.opensab.app.ui.rides.RideChipState
import com.opensab.app.ui.rides.RideDetailScreen
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.rides.PreciseLocationNotice
import com.opensab.app.ui.rides.PreciseLocationPrompt
import com.opensab.app.ui.maintenance.MaintenanceScreen
import com.opensab.app.ui.maintenance.MaintenanceUiEvent
import com.opensab.app.ui.maintenance.MaintenanceViewModel
import com.opensab.app.ui.rides.messageRes
import com.opensab.app.ui.rides.rememberPreciseLocationPrompt
import com.opensab.app.ui.rides.rememberTickingMillis
import com.opensab.app.ui.rides.rideLineOf
import com.opensab.app.ui.rides.RideDetailUiEvent
import com.opensab.app.ui.rides.RideDetailViewModel
import com.opensab.app.ui.rides.RideSettingsScreen
import com.opensab.app.ui.rides.RideSettingsUiEvent
import com.opensab.app.ui.rides.RideSettingsViewModel
import com.opensab.app.ui.rides.RideStatsScreen
import com.opensab.app.ui.rides.AllRidesMapScreen
import com.opensab.app.ui.rides.RideStatsUiEvent
import com.opensab.app.ui.rides.RideStatsViewModel
import com.opensab.app.ui.rides.RidesScreen
import com.opensab.app.ui.rides.map.WarmRideMap
import com.opensab.app.ui.rides.map.rememberMapBackdrop
import com.opensab.app.ui.rides.map.rememberMapLayerPicker
import com.opensab.app.ui.rides.RidesUiEvent
import com.opensab.app.ui.rides.RidesViewModel
import com.opensab.app.ui.rides.ShareRide
import com.opensab.app.ui.riding.RidingMenuViewModel
import com.opensab.app.ui.scan.ScanBanners
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanUiEvent
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.app.ui.scan.resolve
import com.opensab.app.ui.sessions.SessionsScreen
import com.opensab.app.ui.sessions.SessionsUiEvent
import com.opensab.app.ui.sessions.SessionsViewModel
import com.opensab.app.ui.sessions.ShareZip
import com.opensab.app.ui.setup.SetupCard
import com.opensab.app.ui.setup.SetupRoute
import com.opensab.app.ui.setup.SetupViewModel
import com.opensab.app.ui.settings.GpxRouteRoute
import com.opensab.app.ui.settings.SettingsScreen
import com.opensab.app.ui.settings.SettingsSubScreen
import com.opensab.app.ui.settings.SettingsUiEvent
import com.opensab.app.ui.settings.SettingsUiIntent
import com.opensab.app.ui.settings.SettingsViewModel
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsScreen
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsUiEvent
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsViewModel
import com.opensab.app.ui.update.AppUpdateBanner
import com.opensab.app.ui.update.AppUpdateSheet
import com.opensab.app.ui.update.AppUpdateUiEvent
import com.opensab.app.ui.update.AppUpdateViewModel
import com.opensab.app.ui.update.shouldShowBanner
import com.opensab.app.debug.ClusterLabLauncher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Navigation 3 host. Every route resolves its own Hilt ViewModel and reacts to its own one-off
 * events, so every move between routes has exactly one origin: an event, never a callback the
 * screen was handed.
 */
@Composable
fun OpenSabApp(
    inbox: OutsideInbox,
    modifier: Modifier = Modifier,
    onMenuInFront: (Boolean) -> Unit = {},
    onOutOfSetup: () -> Unit = {},
) {
    val startViewModel: AppStartViewModel = hiltViewModel()
    val startRoute: AppRoute? by startViewModel.startRoute.collectAsStateWithLifecycle()

    when (val route = startRoute) {
        // "Not known yet". One frame of the theme's background rather than a jump: composing
        // NavDisplay with Scan and correcting it once DataStore answers would flash the scan
        // screen on every first run.
        null -> Unit
        else -> {
            OpenSabNavigation(
                route = route,
                restoresSetup = startViewModel.restoresSetup,
                inbox = inbox,
                onMenuInFront = onMenuInFront,
                onOutOfSetup = onOutOfSetup,
                modifier = modifier,
            )
            SideEffect(startViewModel::onNavigationRestored)
        }
    }
}

/**
 * The host proper, composed only once the first route is known, which is decided once and never
 * re-evaluated. What is open belongs to its [AppNavigator]; the screens here only send it their events.
 */
@Composable
private fun OpenSabNavigation(
    route: AppRoute,
    restoresSetup: Boolean,
    inbox: OutsideInbox,
    onMenuInFront: (Boolean) -> Unit,
    onOutOfSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val tabsViewModel: MainTabsViewModel = hiltViewModel()
    val navigator = rememberAppNavigator(
        start = route,
        // Also in the background, so that coming back never shows the root of a link that is gone.
        connected = tabsViewModel.connected.collectAsState(),
        restoresSetup = restoresSetup,
        exit = { activity?.finish() },
    )
    OnceOutOfSetup(navigator, onOutOfSetup)
    val menuInFront = navigator.isMenuInFront
    DisposableEffect(menuInFront) {
        onMenuInFront(menuInFront)
        onDispose { onMenuInFront(false) }
    }
    val badges by tabsViewModel.badges.collectAsStateWithLifecycle()
    val chip by tabsViewModel.rideChip.collectAsStateWithLifecycle()
    val lastRide by tabsViewModel.lastRide.collectAsStateWithLifecycle()
    val setup by tabsViewModel.setup.collectAsStateWithLifecycle()
    val setupViewModel: SetupViewModel = hiltViewModel()
    val updateViewModel: AppUpdateViewModel = hiltViewModel()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        updateViewModel.checkOnStartupIfEligible()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        updateViewModel.refreshInstallPermission()
    }
    ObserveAsEvents(updateViewModel.uiEvents) { event ->
        when (event) {
            is AppUpdateUiEvent.LaunchIntent -> {
                try {
                    context.startActivity(event.intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                } catch (_: SecurityException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                }
            }
            AppUpdateUiEvent.LaunchFailed -> {
                Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val refusedEdits by tabsViewModel.refusedRideEdits.collectAsStateWithLifecycle()
    LaunchedEffect(refusedEdits, navigator.isBusy) {
        if (refusedEdits.isEmpty() || navigator.isBusy) return@LaunchedEffect
        refusedEdits.forEach { Toast.makeText(context, it.messageRes(), Toast.LENGTH_LONG).show() }
        tabsViewModel.onRefusedRideEditsShown(refusedEdits)
    }
    val precise = rememberPreciseLocationPrompt(rideLogOn = chip.enabled)
    var preciseNoticeShown by remember { mutableStateOf(precise.memory.noticeShown) }
    fun onPreciseNoticeDone() {
        precise.memory.noticeShown = true
        preciseNoticeShown = true
    }
    OutsideRequests(navigator, inbox, updateViewModel::openSheetFromNotification, updateViewModel::closeSheet) {
        if (updateState.isSheetOpen) return@OutsideRequests
        if (!PreciseLocationPrompt.showUpdateNotice(precise.need, chip.setupSeen, preciseNoticeShown)) return@OutsideRequests
        PreciseLocationNotice(
            need = precise.need,
            onAct = {
                onPreciseNoticeDone()
                precise.act()
            },
            onDismiss = ::onPreciseNoticeDone,
        )
    }

    val dispatch = navigator::dispatch
    val lastRideCard: (@Composable () -> Unit)? = lastRide?.let { last -> { LastRideCard(last, onOpen = navigator::openLastRide) } }

    // Owned here, set by the ride detail while it is open: the tab bar steps aside for its map.
    // Held by the entry that asked, so one detail leaving never clears what another one set.
    var immersiveOwner by remember { mutableStateOf<Any?>(null) }

    val provider: (AppRoute) -> NavEntry<AppRoute> = entryProvider {
        entry<AppRoute.Scan> {
            val viewModel: VehicleScanViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val problemViewModel: ConnectionProblemViewModel = hiltViewModel()
            val problem by problemViewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(problemViewModel.uiEvents) { event ->
                when (event) {
                    ConnectionProblemEvent.OpenBluetoothSettings -> context.openBluetoothSettings()
                }
            }
            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is VehicleScanUiEvent.NavigateToPermissions ->
                        dispatch(TabAction.Push(AppRoute.Permissions))
                    is VehicleScanUiEvent.ShowError ->
                        Toast.makeText(context, event.error.resolve(context), Toast.LENGTH_SHORT)
                            .show()
                }
            }

            VehicleScanScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                updateBanner = {
                    ScanBanners(
                        problem = problem,
                        onProblemIntent = problemViewModel::sendIntent,
                        setup = {
                            if (setup.isDue) {
                                Spacer(modifier = Modifier.height(8.dp))
                                SetupCard(setup.isHalfway, onOpen = navigator::openSetup)
                            }
                        },
                        update = {
                            if (updateState.shouldShowBanner()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                AppUpdateBanner(
                                    state = updateState.updateState,
                                    onOpenSheet = updateViewModel::openSheet,
                                    onStartDownload = updateViewModel::downloadUpdate,
                                    onCancelDownload = updateViewModel::cancelDownload,
                                    onInstall = updateViewModel::installReadyApk,
                                    onDismiss = updateViewModel::dismissBanner,
                                )
                            }
                        },
                    )
                },
                lastRide = lastRideCard,
            )
        }
        entry<AppRoute.Dashboard> {
            val viewModel: DashboardViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is DashboardUiEvent.NavigateToPermissions ->
                        dispatch(TabAction.Push(AppRoute.Permissions))
                    is DashboardUiEvent.ShowToast ->
                        Toast.makeText(context, event.messageResId, Toast.LENGTH_SHORT).show()
                }
            }

            val menuViewModel: RidingMenuViewModel = hiltViewModel()
            val menu by menuViewModel.uiState.collectAsStateWithLifecycle()
            val rideChip = RideChipState.of(chip.live, chip.halted, chip.enabled, precise.need == PreciseLocationNeed.NONE)

            DashboardLiveScreen(
                state = state,
                menu = menu,
                onIntent = viewModel::sendIntent,
                onMenuIntent = menuViewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                rideLine = rideLineOf(rideChip, chip.unit, { rememberTickingMillis() }, precise.act),
                rideChip = {
                    RideChip(
                        state = rideChip,
                        unit = chip.unit,
                        nowMillis = rememberTickingMillis(),
                        onToggle = tabsViewModel::setRideLog,
                        onAllow = precise.act,
                    )
                },
            )
        }
        entry<AppRoute.RootMenuSettings> {
            val viewModel: RootMenuSettingsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RootMenuSettingsUiEvent.NavigateBack -> dispatch(TabAction.Close(AppRoute.RootMenuSettings))
                }
            }

            RootMenuSettingsScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize()
            )
        }
        entry<AppRoute.Permissions> {
            PermissionsRoute(
                onNavigateBack = { dispatch(TabAction.Close(AppRoute.Permissions)) },
                modifier = Modifier.fillMaxSize()
            )
        }
        entry<AppRoute.Setup> {
            SetupRoute(
                viewModel = setupViewModel,
                onLeave = {
                    // It has asked for the location already, or was told not now.
                    onPreciseNoticeDone()
                    dispatch(TabAction.Close(AppRoute.Setup))
                },
                onNavigateToPermissions = { dispatch(TabAction.Push(AppRoute.Permissions)) },
            )
        }
        entry<AppRoute.Settings> {
            SettingsRoute(
                route = AppRoute.Settings,
                dispatch = dispatch,
                context = context,
                onOpenUpdates = updateViewModel::openSheet,
                onOpenSetup = navigator::openSetup.takeUnless { badges.linked },
            )
        }
        entry<AppRoute.AiSettings> {
            SettingsRoute(
                route = AppRoute.AiSettings,
                dispatch = dispatch,
                context = context,
                initialSubScreen = SettingsSubScreen.LOCAL_AI,
                onExitSubScreen = { dispatch(TabAction.Close(AppRoute.AiSettings)) },
                onOpenUpdates = updateViewModel::openSheet,
            )
        }
        entry<AppRoute.Rides> {
            val viewModel: RidesViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is RidesUiEvent.NavigateToDetail -> dispatch(TabAction.Push(AppRoute.RideDetail(event.rideId)))
                    RidesUiEvent.NavigateToStats -> dispatch(TabAction.Push(AppRoute.RideStats))
                    is RidesUiEvent.Share -> ShareRide.launch(context, event.file, event.mime, ShareRide.Action.SEND)
                    RidesUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.rides_export_failed, Toast.LENGTH_SHORT).show()
                }
            }

            WarmRideMap(hasRides = !state.noRidesAtAll, recording = badges.recording)
            RidesScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                query = viewModel.query,
                modifier = Modifier.fillMaxSize(),
                precise = precise.need,
                onPrecise = precise.act,
                onOpenSettings = { dispatch(TabAction.Push(AppRoute.RideSettings)) },
            )
        }
        entry<AppRoute.RideDetail> { key ->
            val viewModel: RideDetailViewModel = hiltViewModel<RideDetailViewModel, RideDetailViewModel.Factory>(
                creationCallback = { factory -> factory.create(key.rideId) }
            )
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RideDetailUiEvent.NavigateBack -> dispatch(TabAction.Close(key))
                    is RideDetailUiEvent.Share -> ShareRide.launch(context, event.file, event.mime, event.action)
                    RideDetailUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.rides_export_failed, Toast.LENGTH_SHORT).show()
                    RideDetailUiEvent.AiSummaryFailed ->
                        Toast.makeText(context, R.string.rides_ai_suggest_failed, Toast.LENGTH_SHORT).show()
                }
            }

            val owner = remember { Any() }
            // The detail is the map edge to edge with its sheet: no tab bar while it is open.
            LaunchedEffect(Unit) { immersiveOwner = owner }
            DisposableEffect(Unit) { onDispose { if (immersiveOwner === owner) immersiveOwner = null } }
            RideDetailScreen(
                state = state,
                backdrop = rememberMapBackdrop(state.scene.bounds),
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                onPickLayer = rememberMapLayerPicker(),
                onOpenSettings = { dispatch(TabAction.Push(AppRoute.RideSettings)) },
                onOpenAiSettings = { dispatch(TabAction.Push(AppRoute.AiSettings)) },
            )
        }
        entry<AppRoute.RideMapAll> {
            val viewModel: RideStatsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val owner = remember { Any() }
            LaunchedEffect(Unit) { immersiveOwner = owner }
            DisposableEffect(Unit) { onDispose { if (immersiveOwner === owner) immersiveOwner = null } }
            AllRidesMapScreen(
                scene = state.scene,
                backdrop = rememberMapBackdrop(state.scene.bounds),
                onBack = { dispatch(TabAction.Close(AppRoute.RideMapAll)) },
                modifier = Modifier.fillMaxSize(),
                rides = state.rides,
                unit = state.unit,
                zone = state.zone,
                onOpenRide = { rideId -> dispatch(TabAction.Push(AppRoute.RideDetail(rideId))) },
                onPickLayer = rememberMapLayerPicker(),
            )
        }
        entry<AppRoute.RideStats> {
            val viewModel: RideStatsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is RideStatsUiEvent.NavigateToDetail -> dispatch(TabAction.Push(AppRoute.RideDetail(event.rideId)))
                    RideStatsUiEvent.NavigateBack -> dispatch(TabAction.Close(AppRoute.RideStats))
                    RideStatsUiEvent.NavigateToMap -> dispatch(TabAction.Push(AppRoute.RideMapAll))
                }
            }

            RideStatsScreen(state = state, backdrop = rememberMapBackdrop(state.scene.bounds), onIntent = viewModel::sendIntent, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.RideSettings> {
            val viewModel: RideSettingsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RideSettingsUiEvent.NavigateBack -> dispatch(TabAction.Close(AppRoute.RideSettings))
                }
            }

            RideSettingsScreen(state = state, onIntent = viewModel::sendIntent, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.Maintenance> {
            val viewModel: MaintenanceViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    MaintenanceUiEvent.NavigateBack -> dispatch(TabAction.Close(AppRoute.Maintenance))
                }
            }

            MaintenanceScreen(state = state, onIntent = viewModel::sendIntent, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.Backup> {
            BackupRoute(onBack = { dispatch(TabAction.Close(AppRoute.Backup)) }, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.Sessions> {
            val viewModel: SessionsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    SessionsUiEvent.NavigateBack -> dispatch(TabAction.Close(AppRoute.Sessions))
                    SessionsUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.sessions_export_failed, Toast.LENGTH_SHORT).show()
                    is SessionsUiEvent.Share -> ShareZip.launch(context, event.zip)
                }
            }

            SessionsScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    TabsDisplay(
        navigator = navigator,
        badges = badges,
        provider = provider,
        modifier = modifier.fillMaxSize(),
        immersive = immersiveOwner != null,
    )

    if (updateState.isSheetOpen) {
        AppUpdateSheet(
            state = updateState,
            onDismiss = updateViewModel::closeSheet,
            onCheckNow = updateViewModel::checkNow,
            onStartDownload = updateViewModel::downloadUpdate,
            onCancelDownload = updateViewModel::cancelDownload,
            onInstall = updateViewModel::installReadyApk,
            onRequestUnknownSources = updateViewModel::requestUnknownSourcesPermission,
            onSetAutoCheck = updateViewModel::setAutoCheckUpdates,
        )
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ClusterLabEntryPoint {
    fun clusterLabLauncher(): ClusterLabLauncher
}

@Composable
private fun SettingsRoute(
    route: AppRoute,
    dispatch: (TabAction) -> Unit,
    context: android.content.Context,
    initialSubScreen: SettingsSubScreen? = null,
    onExitSubScreen: (() -> Unit)? = null,
    onOpenUpdates: () -> Unit = {},
    onOpenSetup: (() -> Unit)? = null,
) {
    val viewModel: SettingsViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.sendIntent(SettingsUiIntent.LocalNetworkRequestFinished)
    }
    // Leaving the picker without a file changes nothing.
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.sendIntent(SettingsUiIntent.ImportAiModel(it.toString())) }
    }

    ObserveAsEvents(viewModel.uiEvents) { event ->
        when (event) {
            is SettingsUiEvent.NavigateBack -> dispatch(TabAction.Close(route))
            is SettingsUiEvent.NavigateToPermissions ->
                dispatch(TabAction.Push(AppRoute.Permissions))
            is SettingsUiEvent.RequestLocalNetwork ->
                localNetworkLauncher.launch(AndroidLocalNetworkAccess.PERMISSION)
            is SettingsUiEvent.NavigateToRootMenu ->
                dispatch(TabAction.Push(AppRoute.RootMenuSettings))
            is SettingsUiEvent.ShowToast ->
                Toast.makeText(context, event.messageResId, Toast.LENGTH_SHORT).show()
            SettingsUiEvent.NavigateToRideLog ->
                dispatch(TabAction.Push(AppRoute.RideSettings))
            SettingsUiEvent.NavigateToMaintenance ->
                dispatch(TabAction.Push(AppRoute.Maintenance))
            is SettingsUiEvent.NavigateToSessions ->
                dispatch(TabAction.Push(AppRoute.Sessions))
        }
    }

    val launcher = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, ClusterLabEntryPoint::class.java)
            .clusterLabLauncher()
    }
    SettingsScreen(
        clusterLabLauncher = launcher,
        state = state,
        onIntent = viewModel::sendIntent,
        modifier = Modifier.fillMaxSize(),
        initialSubScreen = initialSubScreen,
        onExitSubScreen = onExitSubScreen,
        onOpenUpdates = onOpenUpdates,
        onOpenBackup = { dispatch(TabAction.Push(AppRoute.Backup)) },
        onOpenSetup = onOpenSetup,
        gpxRoute = { GpxRouteRoute() },
        // Many file managers do not know these extensions, so everything is shown and the content decides.
        onPickAiModel = {
            try {
                modelPicker.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                viewModel.sendIntent(SettingsUiIntent.AiModelPickerMissing)
            }
        },
        sosContact = viewModel.sosContact,
    )
}
