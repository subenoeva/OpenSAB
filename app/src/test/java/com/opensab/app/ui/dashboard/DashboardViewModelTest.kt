package com.opensab.app.ui.dashboard

import app.cash.turbine.test
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.music.MusicManager
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mac = "AA:BB:CC:11:22:33"

    @Test
    fun initialStateIsDisconnectedWithNoVehicle() = runTest {
        val viewModel = createViewModel()

        assertEquals(SabSessionState.Disconnected, viewModel.uiState.value.sessionState)
        assertNull(viewModel.uiState.value.activeVehicle)
        assertEquals("", viewModel.uiState.value.musicState.metadata.title)
    }

    @Test
    fun reflectsTheOrchestratorSessionAndItsVehicle() = runTest {
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(sabSessions = sessions)

        sessions.emitConnected(mac)

        assertTrue(viewModel.uiState.value.sessionState is SabSessionState.Connected)
        assertEquals(mac, viewModel.uiState.value.activeVehicle?.macAddress)
    }

    @Test
    fun keepsTheLastVehicleOnScreenWhenTheLinkDrops() = runTest {
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(sabSessions = sessions)

        sessions.emitConnected(mac)
        sessions.emit(SabSessionState.Disconnected)

        assertEquals(SabSessionState.Disconnected, viewModel.uiState.value.sessionState)
        assertEquals(
            "Blanking out the motorcycle identity mid-ride reads as a crash",
            mac,
            viewModel.uiState.value.activeVehicle?.macAddress
        )
    }

    @Test
    fun `disconnect asks the service`() = runTest {
        val launcher = RecordingSessionLauncher()
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.Disconnect)

        assertEquals(listOf(SessionOrigin.DASHBOARD), launcher.stops)
    }

    @Test
    fun aLinkThatDiesOnItsOwnAsksTheServiceForNothing() = runTest {
        val launcher = RecordingSessionLauncher()
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)

        sessions.emit(SabSessionState.Disconnected)

        assertEquals(SabSessionState.Disconnected, viewModel.uiState.value.sessionState)
        assertEquals(emptyList<SessionOrigin>(), launcher.stops)
    }

    @Test
    fun musicStateUpdatesAreReflectedInUiState() = runTest {
        val musicManager = FakeMusicManager()
        val viewModel = createViewModel(musicManager = musicManager)

        musicManager.emitMusic(
            MusicState(
                status = PlaybackStatus.PLAYING,
                metadata = TrackMetadata("Yesterday", "The Beatles")
            )
        )

        val music = viewModel.uiState.value.musicState
        assertEquals("Yesterday", music.metadata.title)
        assertEquals("The Beatles", music.metadata.artist)
        assertEquals(PlaybackStatus.PLAYING, music.status)
    }


    // -------------------------------------------------------------------------------------------
    // Mirror
    // -------------------------------------------------------------------------------------------

    @Test
    fun `the mirrored state reaches the screen`() = runTest {
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror)

        assertEquals(MirrorState.Idle, viewModel.uiState.value.mirrorState)

        mirror.publishClusterOwnsScreen()

        assertEquals(
            MirrorState.ClusterOwnsScreen(handoverPending = false),
            viewModel.uiState.value.mirrorState
        )
    }

    @Test
    fun `a tap on a zone injects that very press`() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val token = mirror.mountPage()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 0L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), dispatcher.injected)
    }

    /** The intent queues behind whatever this ViewModel is doing, and the finger does not wait. */
    @Test
    fun `a tap is dated by the finger and not by its delivery`() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val token = mirror.mountPage()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 7L))
        runCurrent()

        assertEquals(listOf(7L), dispatcher.pressedAt)
    }

    /**
     * The UI already disables the zones outside SAB_MODE, so a refusal here means the two states
     * crossed. It is logged and dropped: throwing would take the dashboard down over a press that
     * simply arrived too late.
     */
    @Test
    fun `a refused press leaves the screen standing`() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher().apply { refuse = true }
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val token = mirror.mountPage()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 0L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), dispatcher.injected)
        assertEquals(SabSessionState.Disconnected, viewModel.uiState.value.sessionState)
    }

    @Test
    fun `the handover button asks the coordinator for the screen`() = runTest {
        val coordinator = FakeClusterHandoverCoordinator()
        val viewModel = createViewModel(handoverCoordinator = coordinator)

        viewModel.sendIntent(DashboardUiIntent.RequestHandover)
        runCurrent()

        assertEquals(1, coordinator.handoverRequests)
    }

    // region The media access card

    /**
     * The card **appears** when the grant is missing, so the state is read before anything is
     * collected: a default that guessed "missing" would flash the card on a phone that has it.
     */
    @Test
    fun `should know whether the media access is there before anything is collected`() = runTest {
        val missing = createViewModel(
            permissionStatusReader = deniedNotificationAccess()
        )
        val present = createViewModel()

        assertFalse(missing.uiState.value.mediaAccessGranted)
        assertTrue(present.uiState.value.mediaAccessGranted)
    }

    @Test
    fun `should re-read the media access when the screen comes back`() = runTest {
        val reader = FakePermissionStatusReader(
            statuses = mapOf(PermissionId.NOTIFICATION_ACCESS to PermissionStatus.DENIED),
            fallback = PermissionStatus.GRANTED
        )
        val viewModel = createViewModel(permissionStatusReader = reader)
        assertFalse(viewModel.uiState.value.mediaAccessGranted)

        reader.statuses = mapOf(PermissionId.NOTIFICATION_ACCESS to PermissionStatus.GRANTED)
        viewModel.sendIntent(DashboardUiIntent.RefreshPermissions)

        assertTrue(viewModel.uiState.value.mediaAccessGranted)
    }

    /** The card explains; the permissions screen asks. */
    @Test
    fun `should ask to open the permissions screen instead of the system one`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(DashboardUiIntent.OpenPermissions)

            assertEquals(DashboardUiEvent.NavigateToPermissions, awaitItem())
        }
    }

    private fun deniedNotificationAccess() = FakePermissionStatusReader(
        statuses = mapOf(PermissionId.NOTIFICATION_ACCESS to PermissionStatus.DENIED),
        fallback = PermissionStatus.GRANTED
    )

    // endregion

    /** The music stream runs under `whileSubscribed()`: it starts once `uiState` is observed. */
    private fun TestScope.createViewModel(
        musicManager: MusicManager = FakeMusicManager(),
        handoverCoordinator: ClusterHandoverCoordinator = FakeClusterHandoverCoordinator(),
        sabSessions: SabSessions = FakeSabSessions(),
        launcher: SessionLauncher = RecordingSessionLauncher(),
        projectionMirror: ProjectionMirror = ProjectionMirror(),
        inputDispatcher: InputDispatcher = RecordingMirrorInputDispatcher(),
        crashAlertController: CrashAlertController = crashController(MockSmsSender()),
        permissionEntries: List<PermissionEntry> = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader: PermissionStatusReader = FakePermissionStatusReader(
            fallback = PermissionStatus.GRANTED
        )
    ) = mainDispatcherRule.register(
        DashboardViewModel(
            musicManager = musicManager,
            handoverCoordinator = handoverCoordinator,
            sabSessions = sabSessions,
            sessionLauncher = launcher,
            projectionMirror = projectionMirror,
            inputDispatcher = inputDispatcher,
            crashAlertController = crashAlertController,
            permissionEntries = permissionEntries,
            permissionStatusReader = permissionStatusReader
        )
    ).also { viewModel ->
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
    }

    /** Records what the screen asks of the service, instead of driving a real controller. */
    private class RecordingSessionLauncher : SessionLauncher {
        val starts = mutableListOf<Pair<String, SessionOrigin>>()
        val stops = mutableListOf<SessionOrigin>()

        override fun start(macAddress: String, origin: SessionOrigin) {
            starts += macAddress to origin
        }

        override fun stop(origin: SessionOrigin) {
            stops += origin
        }
    }

    /** The state [SabSessionController] would own, driven by hand instead of by a real pipeline. */
    private class FakeSabSessions : SabSessions {
        private val _state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        override val state: StateFlow<SabSessionState> = _state.asStateFlow()

        fun emit(state: SabSessionState) {
            _state.value = state
        }

        fun emitConnected(macAddress: String) = emit(
            SabSessionState.Connected(
                vehicle = KnownVehicle(
                    macAddress = macAddress,
                    displayName = "Honda Forza 750",
                    vehicleInfo = VehicleInformation(
                        vehicleType = 0x01,
                        displayCapability = byteArrayOf(0x01, 0x02),
                        switchType = SwitchType.TYPE_B,
                        categoryId = 0x01,
                        seriesCode = "RH10",
                        destinationId = DestinationId.EU
                    )
                ),
                session = SecuritySession(
                    macAddress = macAddress,
                    aesKey = ByteArray(16),
                    isValidated = true
                )
            )
        )
    }

    /** Records what the mirror taps ask of the dispatcher, and can refuse like HU_MODE does. */
    private class RecordingMirrorInputDispatcher : InputDispatcher {
        override val events: SharedFlow<HandlebarEvent> = MutableSharedFlow()
        override val currentMode: StateFlow<DashboardMode> =
            MutableStateFlow(DashboardMode.SAB_MODE)
        override val screenGrant: StateFlow<ScreenGrant> = MutableStateFlow(ScreenGrant.CONFIRMED)
        override val screenHold: StateFlow<ScreenHold> = MutableStateFlow(ScreenHold(ScreenGrant.CONFIRMED))

        override fun assumeSabMode(): Boolean = false

        val injected = mutableListOf<FunctionId>()
        val pressedAt = mutableListOf<Long>()
        val renderTokens = mutableListOf<Long?>()
        var refuse = false

        override suspend fun startListening(transport: GattTransport, scope: CoroutineScope) = Unit
        override fun stopListening() = Unit
        override suspend fun requestSabMode(transport: GattTransport, requestId: Int): Result<Unit> =
            Result.success(Unit)

        override suspend fun injectMirrorPress(functionId: FunctionId, renderToken: Long?, pressedAt: Long): Result<Unit> {
            injected += functionId
            this.pressedAt += pressedAt
            renderTokens += renderToken
            return if (refuse) {
                Result.failure(IllegalStateException("The cluster has not granted SAB_MODE"))
            } else {
                Result.success(Unit)
            }
        }

        override suspend fun injectMirrorSelection(index: Int, renderToken: Long, pressedAt: Long): Result<Unit> =
            Result.success(Unit)
    }

    private class FakeMusicManager : MusicManager {
        private val _musicState = MutableStateFlow(MusicState())
        override val currentState: StateFlow<MusicState> = _musicState.asStateFlow()

        fun emitMusic(state: MusicState) {
            _musicState.value = state
        }

        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun togglePlayPause() = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun volumeUp() = Unit
        override fun volumeDown() = Unit
        override fun toggleMute() = Unit
        override fun reset() = Unit
    }

    private class FakeClusterHandoverCoordinator : ClusterHandoverCoordinator {
        var handoverRequests = 0
            private set
        var handoverFailure: Throwable? = null

        override suspend fun requestClusterHandover(): Result<Unit> {
            handoverRequests++
            return handoverFailure?.let { Result.failure(it) } ?: Result.success(Unit)
        }
    }


    @Test
    fun ridingModeOpensFromTheDashboard() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(DashboardUiIntent.OpenRidingMode)
            assertEquals(DashboardUiEvent.NavigateToRidingMode, awaitItem())
        }
    }

    /** The card shows these zones too, and a tap there is as plain as any other. */
    @Test
    fun aTapNeverOpensTheGarageNorReachesADisabledZone() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)

        val garage = mirror.mountPage(MirrorPurpose.TriggerGarage(com.opensab.cluster.garage.GarageReference()))
        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, garage, pressedAt = 0L))
        val disabled = mirror.mountPage(enabled = false)
        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, disabled, pressedAt = 0L))
        runCurrent()

        assertEquals(emptyList<FunctionId>(), dispatcher.injected)
    }

    /** Cancelling names the alert that was drawn. A press does not, so it cancels nothing. */
    @Test
    fun aPressOnTheAlertZoneNeitherCancelsNorReachesTheEngine() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val crash = crashController(MockSmsSender())
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher, crashAlertController = crash)
        crash.startCountdown()
        val token = mirror.publishPage(CrashCountdownPageProvider(crash).mirror(), emptyList())

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 0L))
        runCurrent()

        assertTrue(crash.state.value is CrashAlertState.Countdown)
        assertEquals(emptyList<FunctionId>(), dispatcher.injected)
    }

    /** The engine tells whether it is still about the same thing. Here it only has to get there. */
    @Test
    fun aTapReachesTheEngineAlthoughThePageWasDrawnAgain() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val token = mirror.mountPage()
        mirror.mountPage()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 0L))
        runCurrent()

        assertEquals(listOf(FunctionId.SELECT), dispatcher.injected)
    }

    @Test
    fun staleTapAfterMirrorClearsIsDropped() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val token = mirror.mountPage()
        mirror.clear()
        mirror.mountPage()
        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.SELECT, token, pressedAt = 0L))
        runCurrent()
        assertEquals(emptyList<FunctionId>(), dispatcher.injected)
    }


    /** Only the engine knows whose call that drawing was, and hanging it up must not depend on the next one. */
    @Test
    fun aTapOnACallDrawnAgainIsLeftToTheEngine() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val ana = mirror.mountCall()
        mirror.mountCall()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.BACK, ana, pressedAt = 7L))
        runCurrent()

        assertEquals(listOf(FunctionId.BACK), dispatcher.injected)
        assertEquals(listOf<Long?>(ana), dispatcher.renderTokens)
    }

    @Test
    fun aTapOnACallDoesNotReachThePageThatReplacedIt() = runTest {
        val dispatcher = RecordingMirrorInputDispatcher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, inputDispatcher = dispatcher)
        val ana = mirror.mountCall()
        mirror.mountPage()

        viewModel.sendIntent(DashboardUiIntent.MirrorAction(FunctionId.BACK, ana, pressedAt = 7L))
        runCurrent()

        assertEquals(emptyList<FunctionId>(), dispatcher.injected)
    }


    private fun TestScope.crashController(sms: MockSmsSender) = CrashAlertController(
        alertScope = backgroundScope,
        smsSender = sms,
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
    )

    /** The handover waits for the motorcycle, and the cluster takes its screen back right after the tap. */
    @Test
    fun cancellingFromTheMirrorDependsOnNeitherTheHandoverNorTheMode() = runTest {
        val sms = MockSmsSender()
        val crash = crashController(sms)
        val mirror = ProjectionMirror()
        val dispatcher = RecordingMirrorInputDispatcher().apply { refuse = true }
        val neverAnswered = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> = awaitCancellation()
        }
        val viewModel = createViewModel(
            handoverCoordinator = neverAnswered,
            projectionMirror = mirror,
            inputDispatcher = dispatcher,
            crashAlertController = crash,
        )
        viewModel.sendIntent(DashboardUiIntent.RequestHandover)
        runCurrent()
        crash.startCountdown()
        mirror.publishPage(CrashCountdownPageProvider(crash).mirror(), emptyList())
        val drawn = (mirror.state.value as MirrorState.Projecting).page.alertRun!!

        viewModel.sendIntent(DashboardUiIntent.CancelCrashAlert(drawn))
        mirror.publishClusterOwnsScreen()
        advanceTimeBy(20_000)
        runCurrent()

        assertEquals(0, sms.sendCount)
        assertEquals("Nor does it reach the page underneath", emptyList<FunctionId>(), dispatcher.injected)
    }

    @Test
    fun cancellingFromTheMirrorDoesNotDependOnHowManyTimesItWasRedrawn() = runTest {
        val sms = MockSmsSender()
        val crash = crashController(sms)
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(projectionMirror = mirror, crashAlertController = crash)
        crash.startCountdown()
        val page = CrashCountdownPageProvider(crash)
        val drawn = page.mirror().alertRun!!
        repeat(20) { mirror.publishPage(page.mirror(), emptyList()) }

        viewModel.sendIntent(DashboardUiIntent.CancelCrashAlert(drawn))
        advanceTimeBy(20_000)
        runCurrent()

        assertEquals(0, sms.sendCount)
    }

    /** "Dismiss" on the mirror was sent as a Cancel, which an alert that is over refuses. */
    @Test
    fun dismissingFromTheMirrorPutsTheOutcomeAway() = runTest {
        val sms = MockSmsSender()
        val crash = crashController(sms)
        val viewModel = createViewModel(crashAlertController = crash)
        crash.startCountdown()
        val drawn = crash.alert.value.runId!!
        viewModel.sendIntent(DashboardUiIntent.DismissCrashAlert(drawn))
        assertTrue("Not while it can be cancelled", crash.state.value is CrashAlertState.Countdown)
        advanceTimeBy(15_001)
        runCurrent()
        assertEquals(CrashAlertState.SosSent(), crash.state.value)

        viewModel.sendIntent(DashboardUiIntent.DismissCrashAlert(drawn))

        assertEquals(CrashAlertState.Idle, crash.state.value)
        assertEquals(1, sms.sendCount)
    }

    @Test
    fun cancellingFromTheMirrorDoesNotReachTheNextAlert() = runTest {
        val sms = MockSmsSender()
        val crash = crashController(sms)
        val viewModel = createViewModel(crashAlertController = crash)
        crash.startCountdown(isSimulation = true)
        val drawn = CrashCountdownPageProvider(crash).mirror().alertRun!!
        crash.startCountdown()

        viewModel.sendIntent(DashboardUiIntent.CancelCrashAlert(drawn))
        advanceTimeBy(20_000)
        runCurrent()

        assertEquals(1, sms.sendCount)
    }

    private fun ProjectionMirror.mountCall() = publishPage(
        CallPageProvider(MutableStateFlow(CallInfo("Ana", "", CallStatus.ACTIVE)), englishClusterText, null, null).mirror(),
        emptyList(),
        mount = "call"
    )

    private fun ProjectionMirror.mountPage(
        purpose: MirrorPurpose = MirrorPurpose.Ordinary,
        enabled: Boolean = true
    ) = publishPage(
        MirrorPage(
            "Page", null, emptyList(), ColorId.ORANGE,
            listOf(MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY, enabled = enabled, purpose = purpose))
        ),
        emptyList()
    )
}
