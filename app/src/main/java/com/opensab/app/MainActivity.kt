package com.opensab.app

import kotlinx.coroutines.Dispatchers
import com.opensab.app.source.ride.AndroidDeviceState
import com.opensab.app.ui.rides.CachedRideExports
import com.opensab.app.source.maintenance.MaintenanceReminder
import com.opensab.app.source.ride.RideSavedNotifier
import com.opensab.app.source.safety.CrashAlertScreens
import com.opensab.app.source.update.AppUpdateNotifier
import androidx.compose.runtime.getValue
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.opensab.app.service.ForegroundPromoter
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.AppStartViewModel
import com.opensab.app.ui.OpenSabApp
import com.opensab.app.ui.ScreenOnPolicy
import com.opensab.app.ui.navigation.OutsideInbox
import com.opensab.app.ui.navigation.OutsideRequest
import com.opensab.app.ui.riding.keepScreenOnWhile
import com.opensab.app.ui.safety.SosHost
import com.opensab.app.ui.safety.TellAlertIsInFront
import com.opensab.app.ui.safety.isHandlebarHeard
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSessions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    /** The session state, read from its one owner, `SabSessionController`. */
    @Inject
    lateinit var sabSessions: SabSessions

    @Inject
    lateinit var crashAlertController: CrashAlertController

    @Inject
    lateinit var crashAlertScreens: CrashAlertScreens

    @Inject
    lateinit var projectionMirror: ProjectionMirror

    /** Whether what is on screen is the menu of the motorcycle, as the navigation tells it. */
    private val menuInFront = MutableStateFlow(false)

    @Inject
    lateinit var foregroundPromoter: ForegroundPromoter

    @Inject
    lateinit var rideExports: CachedRideExports

    @Inject
    lateinit var deviceState: AndroidDeviceState

    /**
     * Resolved here and not only inside `OpenSabApp`, because the splash needs something to wait
     * on and a composable is not available yet when it has to be told what to wait for.
     *
     * It is the same object either way: `OpenSabApp` is composed outside any `NavEntry`, so its
     * `hiltViewModel()` resolves against this Activity's `ViewModelStore` and finds this instance.
     * DataStore is read once, by whichever of the two touches it first.
     */
    private val startViewModel: AppStartViewModel by viewModels()

    /** What the notices of the app asked to open, until the navigation takes it. */
    private val inbox = OutsideInbox()

    private val askForPhoneState = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /**
     * Whoever let OpenSAB answer calls before it needed to know the state of the phone has already granted
     * the group both belong to, and Android gives the second without asking. It still has to be requested.
     * Not over the setup assistant, which has a row for both.
     */
    private fun completePhonePermission() {
        if (crashAlertController.state.value !is CrashAlertState.Idle) return
        fun isGranted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        if (isGranted(Manifest.permission.ANSWER_PHONE_CALLS) && !isGranted(Manifest.permission.READ_PHONE_STATE)) {
            askForPhoneState.launch(Manifest.permission.READ_PHONE_STATE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Before super.onCreate: this is what swaps the launch theme for postSplashScreenTheme, and
        // it has to happen before the window is created to have anything to swap.
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        // Coming back through the recent apps repeats the intent of a notification already attended to.
        val fromRecents = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) intent?.outsideRequest()?.let(inbox::ask)

        // The frame in which the start route is not known yet is left blank rather than filled
        // with a guess. The splash covers it: no NavDisplay is composed until DataStore has
        // replied, and nothing flashes in between. A crash alert does not wait for any of it.
        splashScreen.setKeepOnScreenCondition {
            startViewModel.startRoute.value == null && crashAlertController.state.value is CrashAlertState.Idle
        }

        // From onCreate, not STARTED: over the keyguard the activity only reaches STARTED once
        // this flag is set.
        lifecycleScope.launch {
            settingsRepository.settingsFlow
                .map(ScreenOnPolicy::showWhenLocked)
                .distinctUntilChanged()
                .collect { show ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        setShowWhenLocked(show)
                    } else if (show) {
                        @Suppress("DEPRECATION")
                        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
                    } else {
                        @Suppress("DEPRECATION")
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
                    }
                }
        }

        keepScreenOnWhile(
            combine(settingsRepository.settingsFlow, sabSessions.state, menuInFront) { settings, session, menu ->
                ScreenOnPolicy.shouldKeepScreenOn(settings, session, menu)
            }
        )

        enableEdgeToEdge()

        // The tab bar reaches the bottom edge itself. enableEdgeToEdge turns the scrim on, and left on,
        // the system paints a translucent band over three-button navigation and the bar appears to
        // stop short of the edge.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val handlebar = combine(sabSessions.state, projectionMirror.state, ::isHandlebarHeard)
        setContent {
            val alert by crashAlertController.alert.collectAsStateWithLifecycle()
            val handlebarHeard by handlebar.collectAsStateWithLifecycle(initialValue = false)
            TellAlertIsInFront(crashAlertScreens, alert)
            OpenSABTheme {
                SosHost(
                    alert = alert,
                    handlebarHeard = handlebarHeard,
                    onCancel = { runId, isSimulation ->
                        crashAlertController.cancelIfCurrent(runId, simulationOnly = isSimulation)
                    },
                    onDismiss = { runId -> crashAlertController.dismissIfCurrent(runId) },
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        // No permission wall here. The app opens, and the one screen that asks is a
                        // route it navigates to.
                        //
                        // And no safeDrawingPadding either: consuming the insets this high up keeps
                        // the app from ever drawing under the system bars. Every screen below
                        // takes the insets it needs, and decides which of them it wants to scroll
                        // content under.
                        OpenSabApp(inbox, onMenuInFront = { menuInFront.value = it }, onOutOfSetup = ::completePhonePermission)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.outsideRequest()?.let(inbox::ask)
    }

    /** Each notice asks for one thing. */
    private fun Intent.outsideRequest(): OutsideRequest? = when {
        getBooleanExtra(MaintenanceReminder.EXTRA_OPEN_MAINTENANCE, false) -> OutsideRequest.Maintenance
        getBooleanExtra(AppUpdateNotifier.EXTRA_OPEN_UPDATE, false) -> OutsideRequest.Update
        else -> getStringExtra(RideSavedNotifier.EXTRA_RIDE_ID)?.let(OutsideRequest::Ride)
    }

    /**
     * Resumed is the moment Android counts the app as visible, and the only one in which a service
     * started from the ACL receiver can be handed the microphone it was refused.
     */
    override fun onResume() {
        super.onResume()
        foregroundPromoter.onUiVisible()
        // The precise permission has no broadcast: coming back from the dialog or the settings is when it changes.
        deviceState.refreshGnss()
        val now = System.currentTimeMillis()
        lifecycleScope.launch(Dispatchers.IO) { rideExports.sweep(now) }
    }
}
