package com.opensab.app.di

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.app.ble.BondedVehicleSource
import com.opensab.app.ble.GattTransportFactory
import com.opensab.app.service.AndroidSessionLauncher
import com.opensab.app.service.AppVisibility
import com.opensab.app.service.ConnectedVehicleProbe
import com.opensab.app.service.ForegroundPromoter
import com.opensab.app.service.ForegroundServiceGrant
import com.opensab.app.service.ResumeNotice
import com.opensab.app.service.SabConnectionService
import com.opensab.app.service.SessionBootstrapActivity
import com.opensab.app.service.SessionBootstrapper
import com.opensab.app.service.SessionLauncher
import com.opensab.app.service.SessionMarkerKeeper
import com.opensab.app.service.SessionMarkerStore
import com.opensab.app.service.wantedForegroundServiceType
import com.opensab.app.source.session.PrefsSessionMarkerStore
import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.CueSessionAnnouncer
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.audio.HeadsetPresence
import com.opensab.domain.autoconnect.AclPresence
import com.opensab.domain.autoconnect.AutoConnectEvaluator
import com.opensab.domain.settings.SabModeWelcome
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.DefaultSessionPipeline
import com.opensab.sab.session.LinkOpener
import com.opensab.sab.session.LinkRecoveryPolicy
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.ReconnectPolicy
import com.opensab.sab.session.SabSessionController
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAnnouncer
import com.opensab.sab.session.SessionFarewell
import com.opensab.sab.session.SessionParticipant
import com.opensab.sab.session.SessionPipeline
import com.opensab.sab.session.VehiclePresence
import com.opensab.sab.session.StoredVehicleProfileResolver
import com.opensab.sab.session.assignment.DefaultAssignmentManager
import com.opensab.sab.session.ble.DeviceBonder
import com.opensab.sab.session.ble.cts.CtsServer
import com.opensab.sab.session.crypto.SecuritySessionManager
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.SabModeFallbacks
import com.opensab.sab.session.input.SabModeRetry
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.input.WelcomePolicy
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ControlPointGateway
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.projection.TextSanitizer
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.storedProfileResolver
import com.opensab.sab.session.vehicle.DefaultVehicleInfoReader
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The dispatcher [SabSessionController] and every [com.opensab.sab.session.SabSession] it opens run
 * on. `Dispatchers.Default` in the app; tests supply their own `TestDispatcher`
 * directly to the class under test instead of going through Hilt.
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class SessionDispatcher

@Module
@InstallIn(SingletonComponent::class)
object SessionModule {

    /**
     * The stall probe's threshold: a session thread more than this late for
     * its 1 s heartbeat gets logged. The harness passes `null` to disable it; the app always has one.
     */
    private val STALL_THRESHOLD = 250.milliseconds

    /** The bootstrap activity waits 1 s once resumed; past this it was blocked and the receiver starts. */
    private val BOOTSTRAP_CLAIM_TIMEOUT = 5.seconds

    /** Covers the bootstrap activity's `finish()` landing before the service's `onStartCommand`. */
    private const val VISIBILITY_GRACE_MS = 3_000L

    @Provides
    @SessionDispatcher
    fun provideSessionDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    fun provideLiveSessionLinkHolder(): LiveSessionLinkHolder = LiveSessionLinkHolder()

    @Provides
    @Singleton
    fun provideVehicleCapabilitiesHolder(): VehicleCapabilitiesHolder = VehicleCapabilitiesHolder()

    @Provides
    @Singleton
    fun provideVehicleFramePolicy(
        sanitizer: TextSanitizer
    ): VehicleFramePolicy = VehicleFramePolicy(sanitizer)

    /** Adapts [GattTransportFactory] so the session package never has to see it. */
    @Provides
    fun provideLinkOpener(factory: GattTransportFactory): LinkOpener = object : LinkOpener {
        override suspend fun open(macAddress: String) = factory.connect(macAddress)

        override suspend fun reopen(macAddress: String, window: Duration, onLinked: () -> Unit) =
            factory.reconnect(macAddress, window, onLinked)
    }

    @Provides
    fun provideStoredVehicleProfileResolver(
        vehicleRepository: VehicleRepository
    ): StoredVehicleProfileResolver = vehicleRepository.storedProfileResolver()

    @Provides
    @Singleton
    fun provideSessionAnnouncer(
        cuePlayer: CuePlayer,
        headsetPresence: HeadsetPresence
    ): SessionAnnouncer = CueSessionAnnouncer(cuePlayer, headsetPresence, settle = CueSessionAnnouncer.LINK_SETTLE)

    /**
     * What the rider chose for a cluster that is slow to hand over, as the pipeline takes it. Not a
     * provider: a function the end-to-end harness calls too, so a test reads what production reads.
     */
    fun sabModeFallbacksFrom(settingsRepository: SettingsRepository): suspend () -> SabModeFallbacks = {
        val settings = settingsRepository.getSettings()
        SabModeFallbacks(
            rerequestOnHuMode = settings.sabModeRerequestOnHuMode,
            projectWithoutGrant = settings.projectWithoutSabModeGrant,
            welcome = when (settings.sabModeWelcome) {
                SabModeWelcome.OFF -> WelcomePolicy.OFF
                SabModeWelcome.ON_TIMEOUT -> WelcomePolicy.ON_TIMEOUT
                SabModeWelcome.BEFORE_REQUEST -> WelcomePolicy.BEFORE_REQUEST
            }
        )
    }

    /** The engine stays out of the session layer: it only lends the two functions that know of its band. */
    @Provides
    @Singleton
    fun provideSessionFarewell(
        controlPointGateway: ControlPointGateway,
        activeIndicators: ActiveIndicatorsPublisher,
        policy: VehicleFramePolicy,
        capabilitiesHolder: VehicleCapabilitiesHolder,
        requestIdGenerator: RequestIdGenerator,
        inputDispatcher: InputDispatcher,
        baseStateManager: BaseStateManager
    ): SessionFarewell = SessionFarewell(
        gateway = controlPointGateway,
        indicators = activeIndicators,
        policy = policy,
        capabilities = capabilitiesHolder,
        requestIds = requestIdGenerator,
        screenHold = inputDispatcher.screenHold,
        bandMayBeUp = baseStateManager::bottomBandMayBeUpOn,
        onBandCleared = baseStateManager::onBottomBandCleared
    )

    @Provides
    @Singleton
    fun provideSessionPipeline(
        sessionManager: SecuritySessionManager,
        inputDispatcher: InputDispatcher,
        screenProjector: ScreenProjector,
        requestIdGenerator: RequestIdGenerator,
        capabilitiesHolder: VehicleCapabilitiesHolder,
        controlPointGateway: ControlPointGateway,
        sabModeWatchdog: SabModeWatchdog,
        sabModeRetry: SabModeRetry,
        activeIndicators: ActiveIndicatorsPublisher,
        ctsServer: CtsServer,
        liveLinkHolder: LiveSessionLinkHolder,
        announcer: SessionAnnouncer,
        storedProfileResolver: StoredVehicleProfileResolver,
        settingsRepository: SettingsRepository,
        projectionMirror: ProjectionMirror,
        farewell: SessionFarewell,
        clusterText: ClusterTextResolver
    ): SessionPipeline = DefaultSessionPipeline(
        sessionManager = sessionManager,
        vehicleReader = DefaultVehicleInfoReader(),
        assignmentManager = DefaultAssignmentManager(),
        inputDispatcher = inputDispatcher,
        screenProjector = screenProjector,
        requestIdGenerator = requestIdGenerator,
        capabilitiesHolder = capabilitiesHolder,
        controlPointGateway = controlPointGateway,
        sabModeWatchdog = sabModeWatchdog,
        sabModeRetry = sabModeRetry,
        onSabModeNotGranted = projectionMirror::publishGrantOverdue,
        sabModeFallbacks = sabModeFallbacksFrom(settingsRepository),
        activeIndicatorsPublisher = activeIndicators,
        ctsServer = ctsServer,
        clockSyncEnabled = { settingsRepository.getSettings().ctsClockSync },
        liveLinkHolder = liveLinkHolder,
        announcer = announcer,
        storedProfileResolver = storedProfileResolver,
        farewell = farewell,
        welcomeText = { clusterText.resolve(ClusterToken.WELCOME_CONNECTING) }
    )

    @Provides
    @Singleton
    fun provideSabSessionController(
        bonder: DeviceBonder,
        links: LinkOpener,
        pipeline: SessionPipeline,
        participants: @JvmSuppressWildcards List<SessionParticipant>,
        @SessionDispatcher dispatcher: CoroutineDispatcher,
        presence: VehiclePresence,
        crashAlertController: CrashAlertController,
    ): SabSessionController = SabSessionController(
        bonder = bonder,
        links = links,
        pipeline = pipeline,
        participants = participants,
        parent = dispatcher,
        stallThreshold = STALL_THRESHOLD,
        reconnect = ReconnectPolicy.DEFAULT,
        presence = presence,
        alertOngoing = { crashAlertController.state.value !is CrashAlertState.Idle },
        recovery = LinkRecoveryPolicy.ANDROID,
    )

    @Provides
    @Singleton
    fun provideAclPresence(): AclPresence = AclPresence()

    /** Adapts [AclPresence] so the session package never has to see `:domain`. */
    @Provides
    fun provideVehiclePresence(aclPresence: AclPresence): VehiclePresence = VehiclePresence(aclPresence::linked)

    @Provides
    @Singleton
    fun provideSabSessions(controller: SabSessionController): SabSessions = controller

    @Provides
    @Singleton
    fun provideSessionMarkerStore(
        @ApplicationContext context: Context
    ): SessionMarkerStore = PrefsSessionMarkerStore(context)

    /** One per process: it remembers the ends it has seen when the service is created again. */
    @Provides
    @Singleton
    fun provideSessionMarkerKeeper(store: SessionMarkerStore): SessionMarkerKeeper =
        SessionMarkerKeeper(store, System::currentTimeMillis)

    @Provides
    @Singleton
    fun provideSessionLauncher(
        @ApplicationContext context: Context
    ): SessionLauncher = AndroidSessionLauncher(context)

    @Provides
    @Singleton
    fun provideSessionBootstrapper(
        @ApplicationContext context: Context,
        launcher: SessionLauncher,
        applicationScope: CoroutineScope
    ): SessionBootstrapper = SessionBootstrapper(
        launcher = launcher,
        overlayGranted = { Settings.canDrawOverlays(context) },
        launchActivity = { SessionBootstrapActivity.launch(context) },
        scope = applicationScope,
        claimTimeout = BOOTSTRAP_CLAIM_TIMEOUT
    )

    @Provides
    @Singleton
    fun provideResumeNotice(@ApplicationContext context: Context): ResumeNotice = ResumeNotice(context)

    /** One per process, like the one time it acts. */
    @Provides
    @Singleton
    fun provideConnectedVehicleProbe(
        @ApplicationContext context: Context,
        controller: SabSessionController,
        settingsRepository: SettingsRepository,
        vehicleRepository: VehicleRepository,
        bondedVehicles: BondedVehicleSource,
        markerStore: SessionMarkerStore,
        visibility: AppVisibility,
        aclPresence: AclPresence,
        bootstrapper: SessionBootstrapper,
        resumeNotice: ResumeNotice
    ): ConnectedVehicleProbe = ConnectedVehicleProbe(
        facts = {
            val canConnect = context.canUseBluetooth()
            ConnectedVehicleProbe.Facts(
                autoConnect = settingsRepository.getSettings().autoConnect,
                canConnect = canConnect,
                busy = controller.state.value !is SabSessionState.Disconnected,
                marker = markerStore.read(),
                knownMacs = vehicleRepository.getAllVehicles().mapTo(mutableSetOf()) { it.macAddress },
                bondedMacs = bondedVehicles.bonded().mapTo(mutableSetOf()) { it.macAddress },
                linkedMacs = if (canConnect) context.linkedMacs() else emptySet(),
                visible = visibility.isVisible(),
                canDrawOverlays = Settings.canDrawOverlays(context),
                nowMillis = System.currentTimeMillis()
            )
        },
        // Without it the retries of a failed connection would take the motorcycle for gone.
        recordLinked = { aclPresence.record(AutoConnectEvaluator.ACTION_ACL_CONNECTED, it) },
        connect = bootstrapper::connectIfFirst,
        notifyResumable = { resumeNotice.show() }
    )

    private fun Context.canUseBluetooth(): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        return permitted && getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    }

    @SuppressLint("MissingPermission")
    private fun Context.linkedMacs(): Set<String> = getSystemService(BluetoothManager::class.java)
        ?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        .mapTo(mutableSetOf()) { it.address }

    @Provides
    @Singleton
    fun provideAppVisibility(): AppVisibility =
        AppVisibility(clock = { SystemClock.elapsedRealtime() }, graceMs = VISIBILITY_GRACE_MS)

    @Provides
    @Singleton
    fun provideForegroundServiceGrant(): ForegroundServiceGrant = ForegroundServiceGrant(Build.VERSION.SDK_INT)

    @Provides
    @Singleton
    fun provideForegroundPromoter(
        @ApplicationContext context: Context,
        grant: ForegroundServiceGrant
    ): ForegroundPromoter = ForegroundPromoter(
        grant = grant,
        wantedType = { context.wantedForegroundServiceType() },
        requestPromotion = {
            context.startService(
                Intent(context, SabConnectionService::class.java).setAction(SabConnectionService.ACTION_PROMOTE)
            )
        }
    )
}
