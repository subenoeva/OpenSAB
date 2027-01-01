package com.opensab.cluster

import com.opensab.cluster.ai.MessageSummaryLookup
import com.opensab.cluster.call.BackgroundedCalls
import com.opensab.cluster.call.CallDialPageProvider
import com.opensab.cluster.call.CallMenuPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.call.callEntryPage
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GarageMenuPageProvider
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageContactSelectPageProvider
import com.opensab.cluster.message.MessageMenuPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.message.QuickMessagePageProvider
import com.opensab.cluster.message.messageEntryPage
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.music.MusicErrorPageProvider
import com.opensab.cluster.music.MusicLoadingPageProvider
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.music.VolumePageProvider
import com.opensab.cluster.music.musicEntryPage
import com.opensab.cluster.nav.NavMenuPageProvider
import com.opensab.cluster.nav.NavVoiceSearchPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.nav.NavigationStop
import com.opensab.cluster.nav.navEntryPage
import com.opensab.cluster.ride.RideActionsPageProvider
import com.opensab.cluster.ride.RidePageProvider
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.speech.ListeningMonitor
import com.opensab.cluster.speech.ListeningTarget
import com.opensab.cluster.text.ClusterPresentation
import com.opensab.cluster.text.RideFigures
import com.opensab.cluster.weather.WeatherPageProvider
import com.opensab.domain.call.CallDialer
import com.opensab.domain.call.CallManager
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.contacts.CallMenuAccess
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.ContactDirectory
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.message.MessageMenuAccess
import com.opensab.domain.message.MessageSource
import com.opensab.domain.message.SmsSender
import com.opensab.domain.music.MusicManager
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.nav.DeviceUnlockSource
import com.opensab.domain.nav.NavigationLauncher
import com.opensab.domain.nav.NavigationManager
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.SpeechRecognizer
import com.opensab.domain.weather.WeatherSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/**
 * Pages that must keep one identity for the session are retained here; subpages are created fresh
 * on every request. The calls that are not obvious:
 * - one [CallPageProvider] shared by the carousel and the interrupt, because
 *   `RINGING -> ACTIVE` hangs on reference equality; the same for [MessagePageProvider];
 * - fresh call and message menus to reload permissions and favorites;
 * - [WeatherPageProvider] fresh on every entrance, so the opening script is offered again and the
 *   cache is re-read; the same for [RidePageProvider], which says its summary once per instance;
 * - the reply page fresh on every dictation, so it always starts listening.
 */
class DefaultPageProviderFactory(
    private val musicManager: MusicManager,
    private val navManager: NavigationManager,
    private val callManager: CallManager,
    private val weatherSource: WeatherSource,
    private val messageSource: MessageSource,
    private val telecomAdapter: TelecomAdapter,
    private val volumeSource: VolumeSource,
    private val speechRecognizer: SpeechRecognizer,
    private val contactDirectory: ContactDirectory,
    private val callDialer: CallDialer,
    private val callMenuAccess: CallMenuAccess,
    private val smsSender: SmsSender,
    private val messageMenuAccess: MessageMenuAccess,
    private val navigationLauncher: NavigationLauncher,
    private val deviceUnlockSource: DeviceUnlockSource,
    private val quickReplies: StateFlow<List<String>>,
    /** The predefined messages for favorites; empty while the rider has them switched off. */
    private val quickMessages: StateFlow<List<String>>,
    private val sentLinger: StateFlow<Duration>,
    /** The visible root menu entries in the rider's order; the graph owns it. */
    private val rootMenuEntries: StateFlow<List<RootMenuEntry>>,
    /** "Handlebar Volume Control"; the graph owns it. */
    private val handlebarVolumeControl: StateFlow<Boolean>,
    /** "Return to menu automatically" on the music page, null for never; the graph owns it. */
    private val musicAutoReturnTimeout: StateFlow<Duration?>,
    /** Every configured webhook action, whether or not the carousel shows them; the graph owns it. */
    private val garageActions: StateFlow<List<GarageAction>>,
    private val garageGate: GarageExecutionGate,
    /** What holding ▼ does; the graph owns it. */
    private val holdDownAction: StateFlow<HoldDownAction>,
    private val rideController: RideController,
    /** "Record rides" and the unit of its figures; the graph owns it. */
    private val rideSettings: StateFlow<RideSettings>,
    private val rideFigures: RideFigures,
    private val inboundCallMode: Flow<InboundCallMode>,
    private val inboundMessageMode: Flow<InboundMessageMode>,
    override val presentation: ClusterPresentation,
    private val replyQuickReplies: StateFlow<List<String>>,
    private val summaryLookup: MessageSummaryLookup,
    private val onChoosingStateChanged: (Boolean) -> Unit,
    /** Shows OpenSAB on the phone, if Android lets it. It must not throw. */
    private val bringAppToFront: () -> Unit,
    /** Told when a page listens and what for. */
    private val listening: ListeningMonitor = ListeningMonitor(),
) : PageProviderFactory {

    /** As long-lived as this factory, so a session that is recovered does not forget it. */
    internal val backgroundedCalls = BackgroundedCalls()

    private val callPageInstance: CallPageProvider by lazy {
        CallPageProvider(
            activeCall = callManager.activeCall,
            copy = presentation.text,
            telecomAdapter = telecomAdapter,
            volumeSource = volumeSource,
            backgrounded = backgroundedCalls
        )
    }

    override fun callMenuPage(): CallMenuPageProvider =
        CallMenuPageProvider(
            access = callMenuAccess,
            dialPageFactory = { seed -> createCallDialPage(seed) },
            copy = presentation.text
        )

    private val messagePageInstance: MessagePageProvider by lazy {
        MessagePageProvider(
            currentMessage = messageSource.currentMessage,
            copy = presentation.text,
            messageSource = messageSource,
            canReply = messageSource.canReply,
            volumeSource = volumeSource,
            replyPageFactory = { createMessageReplyPage() },
            summaryLookup = summaryLookup,
        )
    }

    private val messagePromptPageInstance: MessagePromptPageProvider by lazy {
        MessagePromptPageProvider(
            currentMessage = messageSource.currentMessage,
            copy = presentation.text,
            messageSource = messageSource,
            volumeSource = volumeSource,
            readPageFactory = { messagePage() }
        )
    }

    private fun createMessageMenuPage(): MessageMenuPageProvider =
        MessageMenuPageProvider(
            access = messageMenuAccess,
            selectContactPageFactory = { seed -> createMessageContactSelectPage(seed) },
            copy = presentation.text,
            quickMessages = quickMessages,
            quickMessagePageFactory = { contacts -> createQuickMessagePage(contacts) }
        )

    private val liveNavPageInstance: NavigationPageProvider by lazy {
        NavigationPageProvider(
            navInstruction = navManager.currentInstruction,
            copy = presentation.text,
            navigationManager = navManager,
            volumeSource = volumeSource,
            navigationStop = navigationStop
        )
    }

    private val navMenuPageInstance: NavMenuPageProvider by lazy {
        NavMenuPageProvider(
            voicePageFactory = { createNavVoiceSearchPage() },
            copy = presentation.text
        )
    }

    override fun callPage(): CallPageProvider = callPageInstance

    override fun createWeatherPage(): WeatherPageProvider =
        WeatherPageProvider(
            currentWeather = weatherSource.currentWeather,
            copy = presentation.text,
            captions = presentation.captions,
            weatherSource = weatherSource,
            volumeSource = volumeSource
        )

    override fun messagePage(): MessagePageProvider = messagePageInstance

    override fun liveNavPage(): NavigationPageProvider = liveNavPageInstance.also { it.showTurn() }

    override fun navMenuPage(): NavMenuPageProvider = navMenuPageInstance

    override fun createRootMenuPage(): RootMenuPageProvider =
        RootMenuPageProvider(
            entries = rootMenuEntries,
            musicState = musicManager.currentState,
            navInstruction = navManager.currentInstruction,
            activeCall = callManager.activeCall,
            currentWeather = weatherSource.currentWeather,
            currentMessage = messageSource.currentMessage,
            navigationStop = navigationStop,
            copy = presentation.text,
            musicLoadingPageFactory = { createMusicLoadingPage() },
            messageMenuPageFactory = { createMessageMenuPage() },
            pageFactory = { item ->
                when (item) {
                    RootMenuItem.MUSIC -> createMusicPage()
                    RootMenuItem.VOLUME -> createVolumePage()
                    RootMenuItem.NAVIGATION -> navigationEntry()
                    RootMenuItem.CALL -> callEntryPage(
                        activeCall = callManager.activeCall.value,
                        livePage = { callPage() },
                        menuPage = { callMenuPage() }
                    )
                    RootMenuItem.WEATHER -> createWeatherPage()
                    RootMenuItem.MESSAGE -> messageEntryPage(
                        currentMessage = messageSource.currentMessage.value,
                        readPage = { messagePage() },
                        menuPage = { createMessageMenuPage() }
                    )
                    RootMenuItem.RIDE -> createRidePage()
                    RootMenuItem.GARAGE -> garagePageInstance
                }
            }
        )

    /** Whatever stopping leaves on the phone, such as the map, OpenSAB goes on top of it. */
    private val navigationStop = NavigationStop(navManager.canStopGuidance) {
        navManager.stopGuidance().also { stopped -> if (stopped) bringAppToFront() }
    }

    private fun navigationEntry(): PageProvider = navEntryPage(
        navInstruction = navManager.currentInstruction.value,
        livePage = { liveNavPage() },
        menuPage = { navMenuPage() }
    )

    private fun musicEntry(): PageProvider = musicEntryPage(
        state = musicManager.currentState.value,
        livePage = { createMusicPage() },
        loadingPage = { createMusicLoadingPage() }
    )

    /** One instance, so coming back finds the cursor on the action just fired. */
    private val garagePageInstance: GarageMenuPageProvider by lazy {
        GarageMenuPageProvider(
            actions = garageActions,
            shown = garageGate.shownOn(GarageRoute.MENU),
            present = { garageGate.present(GarageRoute.MENU, it) },
            withdraw = { garageGate.withdraw(it) },
            submit = { garageGate.submit(it) },
            copy = presentation.text
        )
    }

    override val holdDownShortcut: HoldDownShortcut = object : HoldDownShortcut {
        override val label: MirrorActionToken?
            get() = when (holdDownAction.value) {
                HoldDownAction.MUTE -> null
                HoldDownAction.GARAGE -> MirrorActionToken.OPEN_GARAGE.takeIf { garageActions.value.isNotEmpty() }
                HoldDownAction.SWITCH_MUSIC_NAVIGATION -> MirrorActionToken.SWITCH_MUSIC_NAVIGATION
            }

        override fun pageFrom(mounted: PageProvider): PageProvider = when (holdDownAction.value) {
            HoldDownAction.MUTE -> mounted
            HoldDownAction.GARAGE -> garagePageInstance
            HoldDownAction.SWITCH_MUSIC_NAVIGATION -> when (mounted) {
                is MusicPageProvider, is MusicLoadingPageProvider, is MusicErrorPageProvider -> navigationEntry()
                is NavigationPageProvider, is NavMenuPageProvider, is NavVoiceSearchPageProvider -> musicEntry()
                // Coming from anywhere else, the route being guided is the more urgent of the two.
                else -> if (navManager.currentInstruction.value != null) navigationEntry() else musicEntry()
            }
        }
    }

    override fun createInterruptSource(): InterruptSource =
        PriorityInterruptSource(
            CallInterruptSource(
                activeCall = callManager.activeCall,
                mode = inboundCallMode,
                backgrounded = backgroundedCalls,
                callPageFactory = { callPage() }
            ),
            MessageInterruptSource(
                claimingScreen = messageSource.claimingScreen,
                mode = inboundMessageMode,
                promptPageFactory = { messagePromptPageInstance },
                readPageFactory = { messagePage() }
            )
        )

    internal fun createCallDialPage(seed: DialSeed): CallDialPageProvider =
        CallDialPageProvider(
            seed = seed,
            recognizer = listening.watch(speechRecognizer, ListeningTarget.PHONE),
            directory = contactDirectory,
            dialer = callDialer,
            activeCall = callManager.activeCall,
            copy = presentation.text,
            volumeSource = volumeSource
        )

    internal fun createMessageContactSelectPage(seed: DialSeed): MessageContactSelectPageProvider =
        MessageContactSelectPageProvider(
            seed = seed,
            recognizer = listening.watch(speechRecognizer, ListeningTarget.MESSAGE),
            directory = contactDirectory,
            composePageFactory = { target -> createMessageComposePage(target) },
            copy = presentation.text,
            volumeSource = volumeSource
        )

    internal fun createMessageComposePage(target: CallTarget): MessageComposePageProvider =
        MessageComposePageProvider(
            target = target,
            recognizer = listening.watch(speechRecognizer, ListeningTarget.MESSAGE),
            smsSender = smsSender,
            sentLinger = sentLinger,
            copy = presentation.text,
            quickReplies = quickReplies,
            volumeSource = volumeSource
        )

    internal fun createQuickMessagePage(contacts: List<CallTarget>): QuickMessagePageProvider =
        QuickMessagePageProvider(
            contacts = contacts,
            quickMessages = quickMessages,
            smsSender = smsSender,
            sentLinger = sentLinger,
            copy = presentation.text,
            volumeSource = volumeSource
        )

    internal fun createMessageReplyPage(): MessageReplyPageProvider =
        MessageReplyPageProvider(
            recognizer = listening.watch(speechRecognizer, ListeningTarget.MESSAGE),
            messageSource = messageSource,
            sentLinger = sentLinger,
            copy = presentation.text,
            quickReplies = replyQuickReplies,
            volumeSource = volumeSource,
            onChoosingStateChanged = onChoosingStateChanged,
        )

    internal fun createNavVoiceSearchPage(): NavVoiceSearchPageProvider =
        NavVoiceSearchPageProvider(
            recognizer = listening.watch(speechRecognizer, ListeningTarget.NAVIGATION),
            launcher = navigationLauncher,
            unlockSource = deviceUnlockSource,
            navInstructionFlow = navManager.currentInstruction,
            livePageFactory = { liveNavPage() },
            copy = presentation.text,
            volumeSource = volumeSource
        )

    internal fun createMusicPage(): MusicPageProvider =
        MusicPageProvider(
            musicState = musicManager.currentState,
            copy = presentation.text,
            volumeControl = handlebarVolumeControl,
            autoReturnTimeout = musicAutoReturnTimeout,
            musicManager = musicManager
        )

    internal fun createMusicLoadingPage(): MusicLoadingPageProvider =
        MusicLoadingPageProvider(
            musicState = musicManager.currentState,
            copy = presentation.text,
            volumeControl = handlebarVolumeControl,
            livePageFactory = { createMusicPage() },
            errorPageFactory = { createMusicErrorPage() },
            musicManager = musicManager
        )

    internal fun createMusicErrorPage(): MusicErrorPageProvider =
        MusicErrorPageProvider(
            copy = presentation.text,
            volumeControl = handlebarVolumeControl,
            volumeSource = volumeSource,
            musicManager = musicManager
        )

    internal fun createRidePage(): RidePageProvider =
        RidePageProvider(
            controller = rideController,
            settings = rideSettings,
            copy = presentation.text,
            figures = rideFigures,
            volumeSource = volumeSource,
            actionsPageFactory = { segmentId, onDone ->
                RideActionsPageProvider(segmentId, rideController, presentation.text, onDone)
            }
        )

    internal fun createVolumePage(): VolumePageProvider =
        VolumePageProvider(
            volumeLevel = volumeSource.level,
            copy = presentation.text,
            volumeControl = handlebarVolumeControl,
            volumeSource = volumeSource
        )
}
