package com.opensab.app.di

import com.opensab.cluster.text.englishReadyText
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.flow.flowOf
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.cluster.DefaultPageProviderFactory
import com.opensab.cluster.PageVoice
import com.opensab.cluster.allRootMenuEntries
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.music.musicAutoReturnOff
import com.opensab.cluster.music.volumeControlOn
import com.opensab.cluster.text.englishPresentation
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallManager
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.NoPhoneCalls
import com.opensab.domain.call.MockCallDialer
import com.opensab.domain.call.MockTelecomAdapter
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.contacts.MockCallMenuAccess
import com.opensab.domain.contacts.MockContactDirectory
import com.opensab.domain.message.MockMessageMenuAccess
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.music.MockMediaControllerAdapter
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.nav.FakeDeviceUnlockSource
import com.opensab.domain.nav.MockNavigationLauncher
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.domain.speech.MockSpeechSynthesizer
import com.opensab.domain.weather.MockWeatherSource
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Guards the wiring of [VehicleCapabilitiesHolder] through [OrchestratorModule].
 *
 * The holder is what carries the connected cluster's limits from pipeline step 4 to everything
 * that draws, and it only works while every consumer shares one instance. Nothing about that is
 * visible at a call site: a provider handed its own holder would compile, pass every other test,
 * and simply stop degrading — the motorcycle would take full colour on a segment panel and no
 * failure would ever be reported. So the invariant is asserted here rather than trusted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CapabilitiesWiringTest {

    private fun segmentClusterVehicle(): KnownVehicle = KnownVehicle(
        macAddress = "02:00:00:12:34:56",
        displayName = "Honda 052B",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(0x01, 0x02, 0x03),
            switchType = SwitchType.TYPE_A,
            categoryId = 0x01,
            seriesCode = "052B",
            destinationId = DestinationId.EU
        ),
        clusterDisplay = ClusterDisplay.SEGMENT
    )

    private fun createTestPageFactory(
        callManager: CallManager,
        telecomAdapter: TelecomAdapter
    ): DefaultPageProviderFactory = DefaultPageProviderFactory(
        musicManager = OrchestratorModule.provideMusicManager(MockMediaControllerAdapter()),
        navManager = OrchestratorModule.provideNavManager(NavigationNotificationBus(), OwnRouteGuidance.None),
        callManager = callManager,
        weatherSource = MockWeatherSource(),
        messageSource = MockMessageSource(),
        telecomAdapter = telecomAdapter,
        volumeSource = RecordingVolumeSource(),
        speechRecognizer = MockSpeechRecognizer(),
        contactDirectory = MockContactDirectory(),
        callDialer = MockCallDialer(),
        callMenuAccess = MockCallMenuAccess(),
        smsSender = MockSmsSender(),
        messageMenuAccess = MockMessageMenuAccess(),
        navigationLauncher = MockNavigationLauncher(),
        deviceUnlockSource = FakeDeviceUnlockSource(),
        quickReplies = MutableStateFlow(emptyList()),
        quickMessages = MutableStateFlow(emptyList()),
        sentLinger = MutableStateFlow(2.seconds),
        rootMenuEntries = allRootMenuEntries(),
        handlebarVolumeControl = volumeControlOn,
        musicAutoReturnTimeout = musicAutoReturnOff,
        garageActions = kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
        garageGate = com.opensab.cluster.garage.garageGate(),
        holdDownAction = kotlinx.coroutines.flow.MutableStateFlow(com.opensab.domain.settings.HoldDownAction.MUTE),
        rideController = com.opensab.cluster.ride.RecordingRideController(),
        rideSettings = MutableStateFlow(com.opensab.domain.settings.RideSettings()),
        rideFigures = com.opensab.cluster.text.englishRideFigures,
        inboundCallMode = FakeSettingsRepository().settingsFlow.map { it.inboundCallMode }.distinctUntilChanged(),
        inboundMessageMode = FakeSettingsRepository().settingsFlow.map { it.inboundMessageMode }.distinctUntilChanged(),
        presentation = englishPresentation,
        replyQuickReplies = MutableStateFlow(emptyList()),
        summaryLookup = com.opensab.cluster.ai.NoOpMessageSummaryLookup,
        onChoosingStateChanged = {},
        bringAppToFront = {},
    )

    @Test
    fun `the engine the module builds reads the holder the orchestrator adopts into`() = runTest {
        val holder = VehicleCapabilitiesHolder()
        val projector = RecordingScreenProjector()
        val indicators = ActiveIndicatorsPublisher(projector)
        val generator = RequestIdGenerator()
        val telecomAdapter = MockTelecomAdapter()
        val callManager = OrchestratorModule.provideDefaultCallManager(NoAudioFocus, CallNotificationBus(), NoPhoneCalls)

        val engine = OrchestratorModule.provideBaseStateManager(
            screenProjector = projector,
            requestIdGenerator = generator,
            capabilities = holder,
            activeIndicators = indicators,
            projectionMirror = ProjectionMirror(),
            pageVoice = PageVoice({ "" }, MockSpeechSynthesizer(), sessionScope = backgroundScope, audioFocus = NoAudioFocus, verbosity = { VoiceVerbosity.STANDARD }, inCall = flowOf(false)),
            cuePlayer = NoCuePlayer,
            pageFactory = createTestPageFactory(callManager, telecomAdapter),
            navManager = OrchestratorModule.provideNavManager(NavigationNotificationBus(), OwnRouteGuidance.None),
            crashInterruptSource = com.opensab.cluster.safety.CrashInterruptSource(
                com.opensab.cluster.safety.CrashAlertController(
                    alertScope = backgroundScope,
                    smsSender = object : com.opensab.domain.message.SmsSender {
                        override suspend fun send(recipientNumber: String, text: String) = true
                    },
                    cuePlayer = NoCuePlayer,
                    clockMillis = { testScheduler.currentTime },
                    currentSettings = { com.opensab.domain.safety.CrashAlertSettings() },
                ),
                copy = englishReadyText,
            ),
            redrawLanguage = MutableStateFlow("en"),
            presentation = englishPresentation,
            navigationStripMode = MutableStateFlow(NavigationStripMode.ALWAYS),
            garageInterruptSource = com.opensab.cluster.garage.GarageInterruptSource(
                com.opensab.cluster.garage.GaragePromptController(
                    com.opensab.cluster.garage.garageGate(
                        webhookClient = { _, _ -> com.opensab.domain.garage.GarageTriggerResult.Success(200) },
                        secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore(),
                        cuePlayer = NoCuePlayer,
                    )
                ),
                copy = englishReadyText,
            )
        )
        engine.popUpBand.start(backgroundScope)

        // What DefaultSabConnectionOrchestrator does right after reading vehicle identity.
        holder.adopt(segmentClusterVehicle())

        engine.popUpBand.show(PopUpFunction.CALL, PopUpContent("Llamada", ColorId.GREY_LIGHT))
        runCurrent()

        // Had the engine been built with a holder of its own, this modal would have gone out as a
        // modal onto a cluster with no layer to draw one on.
        assertTrue("No modal may reach a segment cluster", projector.shownPopUps.isEmpty())
        assertEquals(ActiveIndicator.PHONE.bit, indicators.mask)
    }

    @Test
    fun `a holder nobody has adopted into degrades nothing`() = runTest {
        val holder = VehicleCapabilitiesHolder()
        val projector = RecordingScreenProjector()
        val indicators = ActiveIndicatorsPublisher(projector)
        val generator = RequestIdGenerator()
        val telecomAdapter = MockTelecomAdapter()
        val callManager = OrchestratorModule.provideDefaultCallManager(NoAudioFocus, CallNotificationBus(), NoPhoneCalls)

        val engine = OrchestratorModule.provideBaseStateManager(
            screenProjector = projector,
            requestIdGenerator = generator,
            capabilities = holder,
            activeIndicators = indicators,
            projectionMirror = ProjectionMirror(),
            pageVoice = PageVoice({ "" }, MockSpeechSynthesizer(), sessionScope = backgroundScope, audioFocus = NoAudioFocus, verbosity = { VoiceVerbosity.STANDARD }, inCall = flowOf(false)),
            cuePlayer = NoCuePlayer,
            pageFactory = createTestPageFactory(callManager, telecomAdapter),
            navManager = OrchestratorModule.provideNavManager(NavigationNotificationBus(), OwnRouteGuidance.None),
            crashInterruptSource = com.opensab.cluster.safety.CrashInterruptSource(
                com.opensab.cluster.safety.CrashAlertController(
                    alertScope = backgroundScope,
                    smsSender = object : com.opensab.domain.message.SmsSender {
                        override suspend fun send(recipientNumber: String, text: String) = true
                    },
                    cuePlayer = NoCuePlayer,
                    clockMillis = { testScheduler.currentTime },
                    currentSettings = { com.opensab.domain.safety.CrashAlertSettings() },
                ),
                copy = englishReadyText,
            ),
            redrawLanguage = MutableStateFlow("en"),
            presentation = englishPresentation,
            navigationStripMode = MutableStateFlow(NavigationStripMode.ALWAYS),
            garageInterruptSource = com.opensab.cluster.garage.GarageInterruptSource(
                com.opensab.cluster.garage.GaragePromptController(
                    com.opensab.cluster.garage.garageGate(
                        webhookClient = { _, _ -> com.opensab.domain.garage.GarageTriggerResult.Success(200) },
                        secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore(),
                        cuePlayer = NoCuePlayer,
                    )
                ),
                copy = englishReadyText,
            )
        )
        engine.popUpBand.start(backgroundScope)

        engine.popUpBand.show(PopUpFunction.CALL, PopUpContent("Llamada", ColorId.GREY_LIGHT))
        runCurrent()

        // Before a motorcycle is identified the baseline is permissive, so an app that never
        // connected behaves exactly as it did before the catalog existed.
        assertEquals(1, projector.shownPopUps.size)
        assertEquals(0, indicators.mask)
    }
}
