package com.opensab.cluster
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.garage.GarageMenuPageProvider
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.music.MusicLoadingPageProvider
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.music.musicAutoReturnOff
import com.opensab.cluster.music.volumeControlOn
import com.opensab.cluster.nav.NavMenuPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.ride.RecordingRideController
import com.opensab.cluster.ride.RideActionsPageProvider
import com.opensab.cluster.ride.RidePageProvider
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.speech.ListeningMonitor
import com.opensab.cluster.speech.ListeningTarget
import com.opensab.cluster.text.englishPresentation
import com.opensab.cluster.text.englishRideFigures
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.MockCallDialer
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.MockCallMenuAccess
import com.opensab.domain.contacts.MockContactDirectory
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageMenuAccess
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.music.RecordingMusicManager
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.nav.FakeDeviceUnlockSource
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.MockNavigationLauncher
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.RecordingNavigationManager
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.domain.weather.MockWeatherSource
import com.opensab.sab.protocol.assignment.FunctionId
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PageProviderFactoryIdentityTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val musicManager = RecordingMusicManager()
    private val navManager = RecordingNavigationManager()
    private val callBus = CallNotificationBus()
    private val callDriver = CallNotificationDriver(callBus)
    private val callManager = DefaultCallManager(callBus, NoAudioFocus)
    private val weatherSource = MockWeatherSource()
    private val messageSource = MockMessageSource()
    private val telecomAdapter = RecordingTelecomAdapter()
    private val volumeSource = RecordingVolumeSource()
    private val speechRecognizer = MockSpeechRecognizer()
    private val contactDirectory = MockContactDirectory()
    private val callDialer = MockCallDialer()
    private val callMenuAccess = MockCallMenuAccess()
    private val smsSender = MockSmsSender()
    private val messageMenuAccess = MockMessageMenuAccess()
    private val navigationLauncher = MockNavigationLauncher()
    private val quickReplies = MutableStateFlow<List<String>>(emptyList())
    private val sentLinger = MutableStateFlow(2.seconds)
    private val inboundCallMode = MutableStateFlow(InboundCallMode.ALERT)
    private val inboundMessageMode = MutableStateFlow(InboundMessageMode.PROMPT)
    private val presentation = englishPresentation
    private val garageActions = MutableStateFlow(listOf(GarageAction("door", "Door", "https://ha.local/door")))
    private val garageGate = garageGate()
    private val holdDownAction = MutableStateFlow(HoldDownAction.MUTE)

    private val rides = RecordingRideController()

    private var timesInFront = 0

    private val listening = ListeningMonitor()

    private fun createFactory(
        callMode: Flow<InboundCallMode> = inboundCallMode,
        messageMode: Flow<InboundMessageMode> = inboundMessageMode
    ): DefaultPageProviderFactory = DefaultPageProviderFactory(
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
        deviceUnlockSource = FakeDeviceUnlockSource(),
        quickReplies = quickReplies,
        quickMessages = MutableStateFlow(emptyList()),
        sentLinger = sentLinger,
        rootMenuEntries = allRootMenuEntries(),
        handlebarVolumeControl = volumeControlOn,
        musicAutoReturnTimeout = musicAutoReturnOff,
        garageActions = garageActions,
        garageGate = garageGate,
        holdDownAction = holdDownAction,
        rideController = rides,
        rideSettings = MutableStateFlow(RideSettings()),
        rideFigures = englishRideFigures,
        inboundCallMode = callMode,
        inboundMessageMode = messageMode,
        presentation = presentation,
        replyQuickReplies = quickReplies,
        summaryLookup = com.opensab.cluster.ai.NoOpMessageSummaryLookup,
        onChoosingStateChanged = {},
        bringAppToFront = { timesInFront++ },
        listening = listening,
    )

    private fun stopNavigationFromItsPage() {
        navManager.state.value = NavInstruction("Turn", "", "200 m", ManeuverType.TURN_LEFT)
        navManager.canStopGuidance.value = true
        val page = createFactory().liveNavPage()
        page.onInput(FunctionId.NEXT)
        page.onInput(FunctionId.SELECT)
    }

    /** The page is one for the whole session, so what it was showing has to be put away by whoever opens it. */
    @Test
    fun navigationOpensOnTheTurnEveryTime() {
        navManager.state.value = NavInstruction("Turn", "", "200 m", ManeuverType.TURN_LEFT)
        navManager.canStopGuidance.value = true
        val factory = createFactory()
        val menu = factory.createRootMenuPage()
        menu.onInput(FunctionId.NEXT)
        assertEquals(RootMenuItem.NAVIGATION, menu.selectedItem)
        fun enter() = (menu.onInput(FunctionId.SELECT) as NavigationAction.Next).page

        val page = enter()
        page.onInput(FunctionId.NEXT)
        assertEquals(listOf("Stop navigation"), page.mirror().lines)

        assertSame(page, enter())
        assertEquals(listOf("200 m"), page.mirror().lines)
    }

    @Test
    fun stoppingTheNavigationBringsOpenSabToTheFront() {
        stopNavigationFromItsPage()

        assertEquals(1, navManager.stopGuidanceCalls)
        assertEquals(1, timesInFront)
    }

    @Test
    fun aNavigationThatCouldNotBeStoppedStaysInFront() {
        navManager.stops = false

        stopNavigationFromItsPage()

        assertEquals(1, navManager.stopGuidanceCalls)
        assertEquals(0, timesInFront)
    }

    @Test
    fun everyPageThatListensSaysWhatFor() = testScope.runTest {
        speechRecognizer.listensUntilReleased = true
        val factory = createFactory()
        val pages = listOf(
            factory.createCallDialPage(DialSeed.Voice) to ListeningTarget.PHONE,
            factory.createMessageContactSelectPage(DialSeed.Voice) to ListeningTarget.MESSAGE,
            factory.createMessageComposePage(CallTarget("Ana", "600100100", PhoneKind.MOBILE)) to ListeningTarget.MESSAGE,
            factory.createMessageReplyPage() to ListeningTarget.MESSAGE,
            factory.createNavVoiceSearchPage() to ListeningTarget.NAVIGATION,
        )
        for ((page, target) in pages) {
            assertNull(listening.target.value)
            val work = launch { (page as WorkingPage).work() }
            runCurrent()
            assertEquals(page.name, target, listening.target.value)
            work.cancel()
            runCurrent()
        }
        assertEquals(pages.size, speechRecognizer.listenCalls)
    }

    @Test
    fun byDefaultHoldingDownIsLeftToThePage() {
        assertNull(createFactory().holdDownShortcut.label)
    }

    @Test
    fun theGarageShortcutNeedsAnActionToOffer() {
        val shortcut = createFactory().holdDownShortcut
        holdDownAction.value = HoldDownAction.GARAGE
        assertEquals(MirrorActionToken.OPEN_GARAGE, shortcut.label)

        garageActions.value = emptyList()
        assertNull(shortcut.label)
    }

    /** The same page as the carousel's, so holding again while on it is recognised as "already there". */
    @Test
    fun theGarageShortcutOpensTheOneGaragePage() {
        val shortcut = createFactory().holdDownShortcut
        holdDownAction.value = HoldDownAction.GARAGE

        val page = shortcut.pageFrom(StubPageProvider("Other", LiveScreenPresets.idle(1)))

        assertTrue(page is GarageMenuPageProvider)
        assertSame(page, shortcut.pageFrom(page))
    }

    @Test
    fun theSwitchGoesFromMusicToNavigationAndBack() {
        val shortcut = createFactory().holdDownShortcut
        holdDownAction.value = HoldDownAction.SWITCH_MUSIC_NAVIGATION
        val elsewhere = StubPageProvider("Other", LiveScreenPresets.idle(1))
        fun isMusic(page: PageProvider) = page is MusicPageProvider || page is MusicLoadingPageProvider

        val music = shortcut.pageFrom(elsewhere)
        assertTrue(isMusic(music))
        val menu = shortcut.pageFrom(music)
        assertTrue(menu is NavMenuPageProvider)
        assertTrue(isMusic(shortcut.pageFrom(menu)))

        navManager.state.value = NavInstruction("Turn", "", "200 m", ManeuverType.TURN_LEFT)
        val live = shortcut.pageFrom(elsewhere)
        assertTrue("guidance wins from anywhere else", live is NavigationPageProvider)
        assertTrue(isMusic(shortcut.pageFrom(live)))
    }

    @Test
    fun messageMenuReloadsGatesOnEveryEntry() {
        val root = createFactory().createRootMenuPage()
        repeat(3) { root.onInput(FunctionId.NEXT) }
        fun enter() = (root.onInput(FunctionId.SELECT) as NavigationAction.Next).page
        assertNotSame(enter(), enter())
    }

    /** Each entrance says the summary of the ride, and an instance says it once. */
    @Test
    fun ridePageIsFreshOnEveryEntrance() {
        val root = createFactory().createRootMenuPage()
        repeat(RootMenuEntry.RIDE.ordinal) { root.onInput(FunctionId.NEXT) }
        fun enter() = (root.onInput(FunctionId.SELECT) as NavigationAction.Next).page

        val first = enter()
        assertTrue("expected a RidePageProvider, got $first", first is RidePageProvider)
        assertNotSame(first, enter())
    }

    @Test
    fun theRidePageOpensTheActionsOfTheRideItShows() {
        rides.live.value = LiveRide("seg", 0L, 0.0, LiveRideStatus.RECORDING)
        val page = createFactory().createRidePage()
        page.render(1)

        val opened = (page.onInput(FunctionId.SELECT) as NavigationAction.Next).page

        assertTrue("expected a RideActionsPageProvider, got $opened", opened is RideActionsPageProvider)
    }

    @Test
    fun callPageIsSingleSessionInstance() {
        val factory = createFactory()
        val first = factory.callPage()
        val second = factory.callPage()
        assertSame("callPage must be a single session instance (R-1)", first, second)
    }

    @Test
    fun callMenuReloadsGatesOnEveryEntry() {
        val factory = createFactory()
        val first = factory.callMenuPage()
        val second = factory.callMenuPage()
        assertNotSame(first, second)
    }

    @Test
    fun weatherPageIsFreshOnEveryEntrance() {
        val factory = createFactory()
        val first = factory.createWeatherPage()
        val second = factory.createWeatherPage()
        assertNotSame("weatherPage must be fresh on every entrance to reset openingScriptOffered (R-3)", first, second)
    }

    @Test
    fun messagePageIsSingleSessionInstance() {
        val factory = createFactory()
        val first = factory.messagePage()
        val second = factory.messagePage()
        assertSame("messagePage must be a single session instance (R-4)", first, second)
    }

    @Test
    fun navigationPagesPreserveSessionIdentity() {
        val factory = createFactory()
        assertSame("liveNavPage must preserve session identity (R-8)", factory.liveNavPage(), factory.liveNavPage())
        assertSame("navMenuPage must preserve session identity (R-9)", factory.navMenuPage(), factory.navMenuPage())
    }

    @Test
    fun carouselAndInterruptShareCallPage() = testScope.runTest {
        callManager.start(backgroundScope)
        val factory = createFactory()

        callDriver.post("Ana", "+34600000000", callType = 1)
        runCurrent()

        val interruptSource = factory.createInterruptSource()
        val interruptPage = interruptSource.interrupting.first { it != null }

        val carousel = factory.createRootMenuPage()
        carousel.onInput(FunctionId.NEXT) // 1: NAVIGATION
        carousel.onInput(FunctionId.NEXT) // 2: CALL
        val nextAction = carousel.onInput(FunctionId.SELECT)
        assertTrue(nextAction is NavigationAction.Next)
        val carouselPage = (nextAction as NavigationAction.Next).page

        assertSame("Interrupt and carousel must share the identical CallPageProvider instance (R-1)", interruptPage, carouselPage)
        assertSame("Factory callPage() contract must match the shared instance (R-1)", factory.callPage(), carouselPage)
    }

    /** With two memories the page would send away a call that its claim keeps bringing back. */
    @Test
    fun theCallPageAndItsClaimShareWhatWasSentAway() = testScope.runTest {
        callManager.start(backgroundScope)
        val factory = createFactory()
        val seen = mutableListOf<PageProvider?>()
        val source = factory.createInterruptSource()
        backgroundScope.launch { source.interrupting.collect { seen += it } }
        callDriver.post("Ana", "+34600000000", callType = 2)
        runCurrent()
        val page = seen.last() as CallPageProvider
        assertSame(factory.callPage(), page)
        assertFalse(page.isBackgrounded)

        factory.backgroundedCalls.send(callManager.activeCall.value!!)
        runCurrent()

        assertTrue(page.isBackgrounded)
        assertNull(seen.last())
    }

    @Test
    fun carouselAndInterruptShareMessagePage() = testScope.runTest {
        val messageMode = MutableStateFlow(InboundMessageMode.READ_DIRECTLY)
        val factory = createFactory(messageMode = messageMode)

        val interruptSource = factory.createInterruptSource()
        val seen = mutableListOf<PageProvider?>()
        val job = backgroundScope.launch { interruptSource.interrupting.collect { seen += it } }
        runCurrent()

        messageSource.setMessage(MessageInfo(sender = "Bob", body = "Hello"))
        runCurrent()

        val interruptPage = seen.last()

        val carousel = factory.createRootMenuPage()
        carousel.onInput(FunctionId.NEXT) // 1: NAVIGATION
        carousel.onInput(FunctionId.NEXT) // 2: CALL
        carousel.onInput(FunctionId.NEXT) // 3: MESSAGE
        val nextAction = carousel.onInput(FunctionId.SELECT)
        assertTrue(nextAction is NavigationAction.Next)
        val carouselPage = (nextAction as NavigationAction.Next).page

        assertSame("Interrupt and carousel must share the identical MessagePageProvider instance (R-4)", interruptPage, carouselPage)
        assertSame("Factory messagePage() contract must match the shared instance (R-4)", factory.messagePage(), carouselPage)
        job.cancel()
    }

    @Test
    fun messageReplyPageIsFreshOnEveryAttempt() {
        val factory = createFactory()
        messageSource.setMessage(MessageInfo("Alice", "Hello"))
        messageSource.setCanReply(true)
        val reader = factory.messagePage()
        val first = (reader.onInput(FunctionId.SELECT) as NavigationAction.Next).page
        val second = (reader.onInput(FunctionId.SELECT) as NavigationAction.Next).page
        assertNotSame("createMessageReplyPage must be fresh on every attempt to ensure ReplyState.Listening (R-5)", first, second)
    }

    @Test
    fun theCallPageSendsAwayWhatItsClaimReads() = testScope.runTest {
        callManager.start(backgroundScope)
        val seen = mutableListOf<PageProvider?>()
        val source = createFactory().createInterruptSource()
        backgroundScope.launch { source.interrupting.collect { seen += it } }
        callDriver.post("Ana", "+34600000000", callType = 2)
        runCurrent()

        seen.last()!!.onInput(FunctionId.BACK)
        runCurrent()

        assertNull(seen.last())
    }
}
