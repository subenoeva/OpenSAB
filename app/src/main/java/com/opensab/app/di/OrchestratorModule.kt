package com.opensab.app.di

import android.content.Context
import android.net.ConnectivityManager
import com.opensab.app.BuildConfig
import com.opensab.app.source.call.AndroidPhoneCalls
import com.opensab.app.source.connectivity.AndroidDefaultNetwork
import com.opensab.app.source.connectivity.ObservedConnectivity
import com.opensab.cluster.CallParticipant
import com.opensab.cluster.RideParticipant
import com.opensab.cluster.call.CallPopUpSource
import com.opensab.cluster.indicators.ListeningBlink
import com.opensab.cluster.indicators.NoNetworkIndicator
import com.opensab.cluster.speech.ListeningMonitor
import com.opensab.cluster.speech.VoicePopUpSource
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.domain.connectivity.ConnectivitySource
import com.opensab.domain.ride.RideCommandSink
import com.opensab.domain.ride.RideController
import com.opensab.domain.ride.RideRecorder
import com.opensab.app.source.music.AppOpenerSeam
import com.opensab.app.source.music.FavoriteMediaRepository
import com.opensab.app.source.music.NotificationListenerLink
import com.opensab.cluster.AutoResumeMusicParticipant
import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.DefaultClusterHandoverCoordinator
import com.opensab.cluster.DefaultPageProviderFactory
import com.opensab.cluster.EngineParticipant
import com.opensab.cluster.IndicatorsParticipant
import com.opensab.cluster.KnownVehicleParticipant
import com.opensab.cluster.PageProviderFactory
import com.opensab.cluster.PageVoice
import com.opensab.cluster.StartStopParticipant
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.indicators.CallIndicator
import com.opensab.cluster.indicators.IndicatorTranslator
import com.opensab.cluster.indicators.MessageIndicator
import com.opensab.cluster.indicators.MusicIndicators
import com.opensab.cluster.indicators.NavigationIndicator
import com.opensab.cluster.message.MessagePreviewStrip
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.music.NowPlayingStrip
import com.opensab.cluster.ride.RideSummaryStrip
import com.opensab.cluster.strip.IdleBottomStrips
import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.text.ClusterPresentation
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.backup.LocalBackup
import com.opensab.domain.call.CallDialer
import com.opensab.domain.call.CallManager
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.PhoneCalls
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.contacts.CallMenuAccess
import com.opensab.domain.contacts.ContactDirectory
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.message.MessageMenuAccess
import com.opensab.domain.message.MessageSource
import com.opensab.domain.message.SmsSender
import com.opensab.domain.music.DefaultMusicManager
import com.opensab.domain.music.MediaControllerAdapter
import com.opensab.domain.music.MusicManager
import com.opensab.domain.music.VolumeSource
import com.opensab.cluster.ai.LocalAiSessionParticipant
import com.opensab.cluster.ai.MessageAiCoordinator
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.music.shouldAutoResume
import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.DeviceUnlockSource
import com.opensab.domain.nav.NavigationLauncher
import com.opensab.domain.nav.NavigationManager
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.settings.FACTORY_ROOT_MENU
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.Tunable
import com.opensab.domain.settings.messagePreviewInUse
import com.opensab.domain.settings.rootMenuRows
import com.opensab.domain.settings.visibleEntries
import com.opensab.domain.speech.SpeechRecognizer
import com.opensab.domain.weather.WeatherSource
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.SessionParticipant
import com.opensab.sab.session.crypto.DefaultSecuritySessionManager
import com.opensab.sab.session.crypto.SecureKeyStore
import com.opensab.sab.session.crypto.SecuritySessionManager
import com.opensab.sab.session.input.DefaultInputDispatcher
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.SabModeRetry
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.sab.session.projection.ControlPointGateway
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.projection.PolicyScreenProjector
import com.opensab.sab.session.projection.ReceiptRetryPolicy
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.projection.TextSanitizer
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.time.Duration

/** The visible root menu entries in the rider's order. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RootMenuEntries

/** What holding ▼ on the handlebar does. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class HoldDown

/** When the next turn is kept in sight under the other pages. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class NavigationStripSetting

/** What goes at the bottom of the cluster when nothing more urgent does. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IdleStripSetting

@Module
@InstallIn(SingletonComponent::class)
object OrchestratorModule {

    /**
     * The one owner of the carousel's layout: resolved once, here, from the stored names. Nothing
     * downstream filters or orders again.
     */
    @Provides
    @Singleton
    @RootMenuEntries
    fun provideRootMenuEntries(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope
    ): StateFlow<List<RootMenuEntry>> = settingsRepository.settingsFlow
        .map { it.rootMenuRows().visibleEntries() }
        .distinctUntilChanged()
        .stateIn(applicationScope, SharingStarted.Eagerly, FACTORY_ROOT_MENU)

    @Provides
    @Singleton
    @HoldDown
    fun provideHoldDownAction(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope
    ): StateFlow<HoldDownAction> = settingsRepository.settingsFlow
        .map { it.holdDownAction }
        .stateIn(applicationScope, SharingStarted.Eagerly, HoldDownAction.MUTE)

    @Provides
    @Singleton
    @NavigationStripSetting
    fun provideNavigationStripMode(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope
    ): StateFlow<NavigationStripMode> = settingsRepository.settingsFlow
        .map { it.navigationStripMode }
        .stateIn(applicationScope, SharingStarted.Eagerly, NavigationStripMode.ALWAYS)

    /**
     * The one place where the changes of each setting are counted, for as long as the process lasts. What is
     * written and undone before this gets to read it does not count, and the setting says again what it said.
     * Once counted it is not lost, even if nobody reads the value in between.
     */
    @Provides
    @Singleton
    @IdleStripSetting
    fun provideIdleStripChoices(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope
    ): StateFlow<IdleStripChoices> = settingsRepository.settingsFlow
        .runningFold(IdleStripChoices()) { before, settings ->
            before.next(settings.messagePreviewInUse(), settings.nowPlayingStrip, settings.rideSummaryStrip)
        }
        .stateIn(applicationScope, SharingStarted.Eagerly, IdleStripChoices())

    @Provides
    @Singleton
    fun provideTextSanitizer(): TextSanitizer = AsciiFoldingTextSanitizer()

    @Provides
    @Singleton
    fun provideSecuritySessionManager(
        keyStore: SecureKeyStore
    ): SecuritySessionManager = DefaultSecuritySessionManager(keyStore)

    /**
     * Single source of projection requestIds: a Receipt is matched to its request by requestId
     * alone, so every writer on the shared ControlPoint must draw from one counter.
     */
    @Provides
    @Singleton
    fun provideRequestIdGenerator(): RequestIdGenerator = RequestIdGenerator()

    /** Single owner of the ControlPoint write path: one command in flight, mutex + FIFO queue. */
    @Provides
    @Singleton
    fun provideControlPointGateway(): ControlPointGateway =
        DefaultControlPointGateway(ReceiptRetryPolicy.RESEND_SCREENS)

    @Provides
    @Singleton
    fun provideInputDispatcher(
        controlPointGateway: ControlPointGateway
    ): InputDispatcher = DefaultInputDispatcher(controlPointGateway)

    /**
     * Single owner of the cluster status bar.
     *
     * The frame carries the whole bitmask, so every writer
     * — the indicator translators of `engine/indicators`, the popup degraded to an indicator — has
     * to OR its bit into one shared publisher instead of writing its own frame.
     */
    @Provides
    @Singleton
    fun provideActiveIndicatorsPublisher(
        screenProjector: ScreenProjector
    ): ActiveIndicatorsPublisher = ActiveIndicatorsPublisher(screenProjector)

    /**
     * Single owner of the mirrored state: the engine writes it and `DashboardViewModel` reads it,
     * so a second instance would be a second truth.
     */
    @Provides
    @Singleton
    fun provideProjectionMirror(): ProjectionMirror = ProjectionMirror()

    @Provides
    @Singleton
    fun provideMusicManager(
        mediaControllerAdapter: MediaControllerAdapter
    ): MusicManager = DefaultMusicManager(mediaControllerAdapter)

    @Provides
    @Singleton
    fun provideNavManager(
        notifications: NavigationNotificationBus,
        ownRoute: OwnRouteGuidance
    ): NavigationManager = DefaultNavigationManager(notifications, ownRoute)

    @Provides
    @Singleton
    fun provideScreenProjector(
        requestIdGenerator: RequestIdGenerator,
        controlPointGateway: ControlPointGateway,
        policy: VehicleFramePolicy,
        holder: VehicleCapabilitiesHolder
    ): ScreenProjector = PolicyScreenProjector(
        delegate = DefaultScreenProjector(requestIdGenerator, controlPointGateway),
        policy = policy,
        holder = holder
    )

    @Provides
    fun providePageProviderFactory(
        musicManager: MusicManager,
        navManager: NavigationManager,
        callManager: CallManager,
        weatherSource: WeatherSource,
        messageSource: MessageSource,
        telecomAdapter: TelecomAdapter,
        volumeSource: VolumeSource,
        speechRecognizer: SpeechRecognizer,
        contactDirectory: ContactDirectory,
        callDialer: CallDialer,
        callMenuAccess: CallMenuAccess,
        smsSender: SmsSender,
        messageMenuAccess: MessageMenuAccess,
        navigationLauncher: NavigationLauncher,
        deviceUnlockSource: DeviceUnlockSource,
        @QuickReplies quickReplies: StateFlow<@JvmSuppressWildcards List<String>>,
        @QuickMessages quickMessages: StateFlow<@JvmSuppressWildcards List<String>>,
        @SentLinger sentLinger: StateFlow<Duration>,
        @RootMenuEntries rootMenuEntries: StateFlow<@JvmSuppressWildcards List<RootMenuEntry>>,
        @HandlebarVolumeControl handlebarVolumeControl: StateFlow<Boolean>,
        @MusicAutoReturnTimeout musicAutoReturnTimeout: StateFlow<Duration?>,
        @GarageActions garageActions: StateFlow<@JvmSuppressWildcards List<GarageAction>>,
        garageGate: GarageExecutionGate,
        @HoldDown holdDownAction: StateFlow<@JvmSuppressWildcards HoldDownAction>,
        rideController: RideController,
        @RideLog rideSettings: StateFlow<@JvmSuppressWildcards RideSettings>,
        rideFigures: RideFigures,
        settingsRepository: SettingsRepository,
        messageAiCoordinator: MessageAiCoordinator,
        presentation: ClusterPresentation,
        appOpener: AppOpenerSeam,
        listening: ListeningMonitor
    ): PageProviderFactory = DefaultPageProviderFactory(
        musicManager = musicManager,
        navManager = navManager,
        callManager = callManager,
        weatherSource = weatherSource,
        messageSource = messageSource,
        telecomAdapter = telecomAdapter,
        volumeSource = volumeSource,
        speechRecognizer = speechRecognizer,
        contactDirectory = contactDirectory,
        callDialer = callDialer,
        callMenuAccess = callMenuAccess,
        smsSender = smsSender,
        messageMenuAccess = messageMenuAccess,
        navigationLauncher = navigationLauncher,
        deviceUnlockSource = deviceUnlockSource,
        quickReplies = quickReplies,
        quickMessages = quickMessages,
        sentLinger = sentLinger,
        rootMenuEntries = rootMenuEntries,
        handlebarVolumeControl = handlebarVolumeControl,
        musicAutoReturnTimeout = musicAutoReturnTimeout,
        garageActions = garageActions,
        garageGate = garageGate,
        holdDownAction = holdDownAction,
        rideController = rideController,
        rideSettings = rideSettings,
        rideFigures = rideFigures,
        inboundCallMode = settingsRepository.settingsFlow.map { it.inboundCallMode }.distinctUntilChanged(),
        inboundMessageMode = settingsRepository.settingsFlow.map { it.inboundMessageMode }.distinctUntilChanged(),
        presentation = presentation,
        replyQuickReplies = messageAiCoordinator.contextualQuickReplies,
        summaryLookup = messageAiCoordinator,
        onChoosingStateChanged = messageAiCoordinator::setChoosingFrozen,
        bringAppToFront = { appOpener.openApp(BuildConfig.APPLICATION_ID) },
        listening = listening,
    )

    /** One for the pages that listen and for whoever shows it. */
    @Provides
    @Singleton
    fun provideListeningMonitor(): ListeningMonitor = ListeningMonitor()

    @Provides
    @Singleton
    fun provideBaseStateManager(
        screenProjector: ScreenProjector,
        requestIdGenerator: RequestIdGenerator,
        capabilities: VehicleCapabilitiesHolder,
        activeIndicators: ActiveIndicatorsPublisher,
        projectionMirror: ProjectionMirror,
        pageVoice: PageVoice,
        cuePlayer: CuePlayer,
        pageFactory: PageProviderFactory,
        navManager: NavigationManager,
        crashInterruptSource: com.opensab.cluster.safety.CrashInterruptSource,
        garageInterruptSource: com.opensab.cluster.garage.GarageInterruptSource,
        @ClusterLanguageSetting clusterLanguage: StateFlow<@JvmSuppressWildcards String?>,
        @NavigationStripSetting navigationStripMode: StateFlow<@JvmSuppressWildcards NavigationStripMode>,
    ): BaseStateManager = BaseStateManager(
        screenProjector = screenProjector,
        requestIdGenerator = requestIdGenerator,
        rootPageFactory = { pageFactory.createRootMenuPage() },
        capabilities = capabilities,
        activeIndicators = activeIndicators,
        projectionMirror = projectionMirror,
        interruptSource = com.opensab.cluster.combineInterruptSources(
            crashInterruptSource,
            pageFactory.createInterruptSource(),
            garageInterruptSource,
        ),
        pageVoice = pageVoice,
        cuePlayer = cuePlayer,
        holdDownShortcut = pageFactory.holdDownShortcut,
        language = clusterLanguage,
        navInstruction = navManager.currentInstruction,
        navigationStripMode = navigationStripMode,
    )

    /**
     * Single owner of the live call: its status, its identity, its timestamp and its audio focus.
     *
     * One instance answers to two types on purpose. [CallManager] is what the engine watches and
     * [TelecomAdapter] is what the call page acts through: the commands that came with the
     * notification sit next to the state they act on, so "which call is live" and "how to act on
     * it" cannot disagree. Two bindings of `DefaultCallManager` would be two calls.
     *
     * @param applicationScope where the calls are watched while a lost link may still come back.
     */
    @Provides
    @Singleton
    fun provideDefaultCallManager(
        audioFocus: AudioFocus,
        notifications: CallNotificationBus,
        phone: PhoneCalls,
        applicationScope: CoroutineScope? = null
    ): DefaultCallManager = DefaultCallManager(notifications, audioFocus, phone, watchScope = applicationScope)

    @Provides
    @Singleton
    fun provideAndroidPhoneCalls(@ApplicationContext context: Context): AndroidPhoneCalls = AndroidPhoneCalls(context)

    @Provides
    @Singleton
    fun providePhoneCalls(calls: AndroidPhoneCalls): PhoneCalls = calls

    @Provides
    @Singleton
    fun provideCallManager(callManager: DefaultCallManager): CallManager = callManager

    @Provides
    @Singleton
    fun provideTelecomAdapter(callManager: DefaultCallManager): TelecomAdapter = callManager

    @Provides
    @Singleton
    fun provideConnectivitySource(
        @ApplicationContext context: Context,
        applicationScope: CoroutineScope
    ): ConnectivitySource = ObservedConnectivity(
        applicationScope,
        AndroidDefaultNetwork(context.getSystemService(ConnectivityManager::class.java))
    )

    /**
     * The status bar translators, one per capability, in the order the sources start: music,
     * navigation, call, message; then the network, and the blink that goes over them. The sources expose state; these decide which bit of
     * ACTIVE_INDICATORS it lights, and the one publisher keeps the write order.
     */
    @Provides
    @Singleton
    fun provideIndicatorTranslators(
        musicManager: MusicManager,
        navManager: NavigationManager,
        callManager: CallManager,
        messageSource: MessageSource,
        activeIndicators: ActiveIndicatorsPublisher,
        connectivity: ConnectivitySource,
        sabModeRetry: SabModeRetry,
        listening: ListeningMonitor,
        capabilities: VehicleCapabilitiesHolder
    ): List<IndicatorTranslator> = listOf(
        MusicIndicators(musicManager.currentState, activeIndicators),
        NavigationIndicator(navManager.currentInstruction, activeIndicators),
        CallIndicator(callManager.activeCall, activeIndicators),
        MessageIndicator(messageSource.currentMessage, activeIndicators),
        NoNetworkIndicator(connectivity.isOnline, activeIndicators, opening = sabModeRetry.windowOpen),
        ListeningBlink(listening.target, capabilities.state, activeIndicators)
    )

    /**
     * The engine and the five sources, engine first so the carousel exists before anything tries
     * to redraw it. The music source is followed by the auto-resume that tells it to play. Then the
     * status bar translators, after the sources they read. Then the known
     * vehicle, the single owner of saving a motorcycle the scanner paired. Then the ride log, last so
     * it closes first. Owned by
     * [com.opensab.sab.session.SabSessionController]: the only class that starts and stops them.
     */
    @Provides
    @Singleton
    fun provideSessionParticipants(
        baseStateManager: BaseStateManager,
        inputDispatcher: InputDispatcher,
        musicManager: MusicManager,
        navManager: NavigationManager,
        callManager: CallManager,
        weatherSource: WeatherSource,
        messageSource: MessageSource,
        indicators: @JvmSuppressWildcards List<IndicatorTranslator>,
        vehicleRepository: VehicleRepository,
        settingsRepository: SettingsRepository,
        favoriteMediaRepository: FavoriteMediaRepository,
        messageAiCoordinator: MessageAiCoordinator,
        localAiEngine: LocalAiEngine,
        rideRecorder: RideRecorder,
        rideSink: RideCommandSink,
        localBackup: LocalBackup,
        crashDetectionParticipant: com.opensab.cluster.safety.CrashDetectionParticipant,
        garageGeofenceParticipant: com.opensab.cluster.garage.GarageGeofenceParticipant,
        garageExecutionGate: GarageExecutionGate,
        notificationListenerLink: NotificationListenerLink,
        callPopUp: CallPopUpSource,
        voicePopUp: VoicePopUpSource,
        idleStrips: IdleBottomStrips,
    ): List<SessionParticipant> = listOf(
        // Before anything that shows a garage action: without a session the gate takes none.
        garageExecutionGate,
        EngineParticipant(baseStateManager, inputDispatcher),
        // The sources below read what it hears.
        StartStopParticipant("notification-listener", { notificationListenerLink.ensureConnected() }, {}),
        StartStopParticipant("music", musicManager::start, musicManager::stop),
        AutoResumeMusicParticipant(musicManager) {
            shouldAutoResume(
                enabled = settingsRepository.getSettings().autoResumeMusicOnConnect,
                favoritePackage = favoriteMediaRepository.favoritePackage.first(),
                status = musicManager.currentState.value.status
            )
        },
        com.opensab.cluster.AutoPauseMusicParticipant(
            musicManager = musicManager,
            enabled = settingsRepository.settingsFlow
                .map { it.autoPauseMusicOnDisconnect }
                .distinctUntilChanged()
        ),
        StartStopParticipant("navigation", navManager::start, navManager::stop),
        CallParticipant(callManager),
        StartStopParticipant("call-popup", callPopUp::start, callPopUp::stop),
        StartStopParticipant("voice-popup", voicePopUp::start, voicePopUp::stop),
        // After the music, and before the messages and the ride say anything.
        StartStopParticipant("idle-strips", idleStrips::start, idleStrips::stop),
        StartStopParticipant("weather", weatherSource::start, weatherSource::stop),
        StartStopParticipant("message", messageSource::start, messageSource::stop),
        LocalAiSessionParticipant(messageAiCoordinator, localAiEngine),
        IndicatorsParticipant(indicators),
        KnownVehicleParticipant(vehicleRepository),
        crashDetectionParticipant,
        garageGeofenceParticipant,
        RideParticipant(rideRecorder, RideModule.retentionOf(rideSink, settingsRepository, localBackup::recover))
    )

    @Provides
    @Singleton
    fun provideCallPopUpSource(
        callManager: CallManager,
        telecom: TelecomAdapter,
        settingsRepository: SettingsRepository,
        inputDispatcher: InputDispatcher,
        sabModeRetry: SabModeRetry,
        capabilities: VehicleCapabilitiesHolder,
        baseStateManager: BaseStateManager,
        handover: ClusterHandoverCoordinator,
        copy: ClusterTextResolver,
    ): CallPopUpSource = CallPopUpSource(
        activeCall = callManager.activeCall,
        mode = settingsRepository.settingsFlow.map { it.inboundCallMode }.distinctUntilChanged(),
        screenHold = inputDispatcher.screenHold,
        opening = sabModeRetry.windowOpen,
        capabilities = capabilities.state,
        band = baseStateManager.popUpBand,
        telecom = telecom,
        handover = handover,
        copy = copy
    )

    @Provides
    @Singleton
    fun provideVoicePopUpSource(
        listening: ListeningMonitor,
        capabilities: VehicleCapabilitiesHolder,
        baseStateManager: BaseStateManager,
        copy: ClusterTextResolver,
    ): VoicePopUpSource =
        VoicePopUpSource(listening.target, capabilities.state, baseStateManager.popUpBand, copy)

    @Provides
    @Singleton
    fun provideIdleBottomStrips(
        @IdleStripSetting choices: StateFlow<@JvmSuppressWildcards IdleStripChoices>,
        baseStateManager: BaseStateManager,
        capabilities: VehicleCapabilitiesHolder,
        messageSource: MessageSource,
        musicManager: MusicManager,
        rideController: RideController,
        @RideLog rideSettings: StateFlow<@JvmSuppressWildcards RideSettings>,
        rideFigures: RideFigures,
        copy: ClusterTextResolver,
        @ClusterLanguageSetting clusterLanguage: StateFlow<@JvmSuppressWildcards String?>,
    ): IdleBottomStrips {
        val stage = baseStateManager.stripStage
        val band = baseStateManager.popUpBand
        return IdleBottomStrips(
            message = MessagePreviewStrip(choices, messageSource.currentMessage, stage, capabilities.state, band, copy),
            nowPlaying = NowPlayingStrip(choices, musicManager.livePlayback, stage, capabilities.state, band),
            rideSummary = RideSummaryStrip(
                choices, rideController, rideSettings, stage, capabilities.state, band, copy, rideFigures, clusterLanguage
            )
        )
    }

    @Provides
    @Singleton
    fun provideSabModeWatchdog(settingsRepository: SettingsRepository): SabModeWatchdog =
        SabModeWatchdog(timeout = settingsRepository.reader(Tunable.SAB_MODE_WAIT))

    @Provides
    @Singleton
    fun provideSabModeRetry(): SabModeRetry = SabModeRetry()

    @Provides
    @Singleton
    fun provideClusterHandoverCoordinator(
        liveLinkHolder: LiveSessionLinkHolder,
        inputDispatcher: InputDispatcher,
        requestIdGenerator: RequestIdGenerator,
        sabModeWatchdog: SabModeWatchdog,
        projectionMirror: ProjectionMirror
    ): ClusterHandoverCoordinator = DefaultClusterHandoverCoordinator(
        liveLinkHolder = liveLinkHolder,
        inputDispatcher = inputDispatcher,
        requestIdGenerator = requestIdGenerator,
        sabModeWatchdog = sabModeWatchdog,
        projectionMirror = projectionMirror
    )
}

