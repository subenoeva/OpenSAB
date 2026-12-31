package com.opensab.app.ui.dashboard

import app.cash.turbine.test
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.garage.garageTouch
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.projection.PopUpPriority
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

        viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration))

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

    /** The session that was confirmed is over, and the service only knows how to stop the current one. */
    @Test
    fun `a disconnect confirmed for a session that was replaced does nothing`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)
        val confirmed = viewModel.uiState.value.sessionGeneration
        sessions.emit(SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU))
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.Disconnect(confirmed))
        runCurrent()

        assertTrue(viewModel.uiState.value.sessionGeneration != confirmed)
        assertEquals(emptyList<SessionOrigin>(), launcher.stops)
    }

    @Test
    fun `a disconnect confirmed for a link that has dropped does nothing`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)
        val confirmed = viewModel.uiState.value.sessionGeneration
        sessions.emit(SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY))

        viewModel.sendIntent(DashboardUiIntent.Disconnect(confirmed))
        runCurrent()

        assertEquals(emptyList<SessionOrigin>(), launcher.stops)
    }

    @Test
    fun `a session is disconnected once however many times it is asked`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)

        repeat(2) { viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration)) }
        runCurrent()
        assertEquals(1, launcher.stops.size)

        sessions.emit(SabSessionState.Disconnected)
        sessions.emitConnected(mac)
        viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration))
        runCurrent()
        assertEquals("The next session has its own way out", 2, launcher.stops.size)
    }

    /** The order still has a queue to go through, so it says which session it is about. */
    @Test
    fun `a disconnect names the session it was confirmed for`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration))
        runCurrent()

        assertEquals(listOf(sessions.state.value.attempt), launcher.confirmedFor)
    }

    @Test
    fun `an alert voids a disconnect already confirmed and leaves the way to ask again`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val crash = crashController(MockSmsSender())
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher, crashAlertController = crash)
        sessions.emitConnected(mac)
        val confirmed = DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration)

        crash.startCountdown()
        viewModel.sendIntent(confirmed)
        runCurrent()
        assertEquals(emptyList<SessionOrigin>(), launcher.stops)

        crash.cancelIfCurrent(crash.alert.value.runId!!)
        viewModel.sendIntent(confirmed)
        runCurrent()
        assertEquals(1, launcher.stops.size)

        // This one had got as far as the service when the next alert started, and was dropped there.
        crash.startCountdown()
        runCurrent()
        crash.cancelIfCurrent(crash.alert.value.runId!!)
        viewModel.sendIntent(confirmed)
        runCurrent()
        assertEquals(2, launcher.stops.size)
    }

    @Test
    fun `a call voids a disconnect already confirmed`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val mirror = ProjectionMirror()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher, projectionMirror = mirror)
        sessions.emitConnected(mac)
        mirror.publishPage(MirrorPage("Page", null, emptyList(), ColorId.BLUE, emptyList()), emptyList())
        mirror.publishPopUp(MirrorPopUp("call", "Alice", PopUpPriority.INCOMING_CALL, emptyList()))

        viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration))
        runCurrent()

        assertEquals(emptyList<SessionOrigin>(), launcher.stops)
    }

    // -------------------------------------------------------------------------------------------
    // Recovery
    // -------------------------------------------------------------------------------------------

    private val attempt = SessionAttemptId("recovering")

    private fun recovering(attempt: SessionAttemptId = this.attempt) =
        SabSessionState.Connecting(ConnectionStep.RECOVERING_LINK, attempt, recovering = true)

    @Test
    fun stoppingARecoveryAsksForItsOwnAttempt() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emit(recovering())

        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(attempt))
        runCurrent()

        assertEquals(listOf(attempt), launcher.recoveriesStopped)
        assertEquals("A session is not what it ends", emptyList<SessionOrigin>(), launcher.stops)
    }

    @Test
    fun stoppingWithAnOldAttemptDoesNothing() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emit(recovering())

        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(SessionAttemptId("old")))
        runCurrent()

        assertEquals(emptyList<SessionAttemptId>(), launcher.recoveriesStopped)
    }

    @Test
    fun stoppingAfterItCameBackDoesNothing() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emit(recovering())
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(sessions.state.value.attempt!!))
        runCurrent()

        assertEquals(emptyList<SessionAttemptId>(), launcher.recoveriesStopped)
    }

    @Test
    fun stoppingDuringACrashAlertDoesNothing() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val crash = crashController(MockSmsSender())
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher, crashAlertController = crash)
        sessions.emit(recovering())
        crash.startCountdown()

        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(attempt))
        runCurrent()

        assertEquals(emptyList<SessionAttemptId>(), launcher.recoveriesStopped)
    }

    @Test
    fun stoppingTwiceAsksOnce() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emit(recovering())

        repeat(2) { viewModel.sendIntent(DashboardUiIntent.StopReconnecting(attempt)) }
        runCurrent()

        assertEquals(1, launcher.recoveriesStopped.size)
    }

    /** A session keeps its attempt through every cut, so having asked once must not use the button up. */
    @Test
    fun theNextCutCanBeStoppedToo() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val viewModel = createViewModel(sabSessions = sessions, launcher = launcher)
        sessions.emit(recovering())
        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(attempt))
        runCurrent()

        sessions.emitConnected(mac)
        sessions.emit(recovering())
        viewModel.sendIntent(DashboardUiIntent.StopReconnecting(attempt))
        runCurrent()

        assertEquals(2, launcher.recoveriesStopped.size)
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
    fun `the handover button asks the coordinator for the screen`() = runTest {
        val coordinator = FakeClusterHandoverCoordinator()
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(handoverCoordinator = coordinator, sabSessions = sessions)
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration))
        runCurrent()

        assertEquals(1, coordinator.handoverRequests)
    }

    /** It may wait behind something else until another session is there, which nobody asked for anything. */
    @Test
    fun `a request made to a session that was replaced does not reach the next one`() = runTest {
        val coordinator = FakeClusterHandoverCoordinator()
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(handoverCoordinator = coordinator, sabSessions = sessions)
        sessions.emitConnected(mac)
        val asked = DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration)
        sessions.emit(SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU))
        sessions.emitConnected(mac)

        viewModel.sendIntent(asked)
        runCurrent()
        assertEquals(0, coordinator.handoverRequests)

        viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration))
        runCurrent()
        assertEquals("The new one can be asked", 1, coordinator.handoverRequests)
    }

    /** The motorcycle takes its time to answer, and an impatient rider taps again. */
    @Test
    fun `a second request does not go out while one is`() = runTest {
        val answers = Channel<Result<Unit>>()
        var requests = 0
        val mirror = ProjectionMirror().apply { publishClusterOwnsScreen() }
        val coordinator = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> {
                requests++
                return answers.receive()
            }
        }
        val sessions = FakeSabSessions()
        val viewModel = createViewModel(handoverCoordinator = coordinator, projectionMirror = mirror, sabSessions = sessions)
        sessions.emitConnected(mac)

        repeat(2) { viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration)) }
        runCurrent()
        assertEquals(1, requests)

        // Written, and the verdict of the cluster still to come.
        mirror.markHandoverRequested()
        answers.send(Result.success(Unit))
        runCurrent()
        assertEquals("Nothing was kept to be sent later", 1, requests)
        viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration))
        runCurrent()
        assertEquals(1, requests)

        mirror.publishGrantOverdue()
        viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration))
        runCurrent()
        assertEquals("That wait is over", 2, requests)
    }

    @Test
    fun `a request the motorcycle does not answer holds nothing else back`() = runTest {
        val sessions = FakeSabSessions()
        val launcher = RecordingSessionLauncher()
        val neverAnswered = object : ClusterHandoverCoordinator {
            override suspend fun requestClusterHandover(): Result<Unit> = awaitCancellation()
        }
        val viewModel = createViewModel(handoverCoordinator = neverAnswered, sabSessions = sessions, launcher = launcher)
        sessions.emitConnected(mac)

        viewModel.sendIntent(DashboardUiIntent.RequestHandover(viewModel.uiState.value.sessionGeneration))
        viewModel.sendIntent(DashboardUiIntent.Disconnect(viewModel.uiState.value.sessionGeneration))
        runCurrent()

        assertEquals(1, launcher.stops.size)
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

    @Test
    fun `should say that calls cannot be answered until the rider allows it`() = runTest {
        val reader = FakePermissionStatusReader(
            statuses = mapOf(
                PermissionId.ANSWER_CALLS to PermissionStatus.DENIED,
                PermissionId.DRAW_OVERLAYS to PermissionStatus.DENIED
            ),
            fallback = PermissionStatus.GRANTED
        )
        val viewModel = createViewModel(permissionStatusReader = reader)
        assertTrue(viewModel.uiState.value.answeringBlocked)

        reader.statuses += mapOf(PermissionId.ANSWER_CALLS to PermissionStatus.GRANTED)
        viewModel.sendIntent(DashboardUiIntent.RefreshPermissions)

        assertFalse(viewModel.uiState.value.answeringBlocked)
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

    /** The mirror and the alert run under `whileSubscribed()`: they start once `uiState` is observed. */
    private fun TestScope.createViewModel(
        handoverCoordinator: ClusterHandoverCoordinator = FakeClusterHandoverCoordinator(),
        sabSessions: SabSessions = FakeSabSessions(),
        launcher: SessionLauncher = RecordingSessionLauncher(),
        projectionMirror: ProjectionMirror = ProjectionMirror(),
        crashAlertController: CrashAlertController = crashController(MockSmsSender()),
        permissionEntries: List<PermissionEntry> = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader: PermissionStatusReader = FakePermissionStatusReader(
            fallback = PermissionStatus.GRANTED
        )
    ) = mainDispatcherRule.register(
        DashboardViewModel(
            handoverCoordinator = handoverCoordinator,
            sabSessions = sabSessions,
            sessionLauncher = launcher,
            projectionMirror = projectionMirror,
            crashAlertController = crashAlertController,
            permissionEntries = permissionEntries,
            permissionStatusReader = permissionStatusReader,
            garage = garageTouch()
        )
    ).also { viewModel ->
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
    }

    /** Records what the screen asks of the service, instead of driving a real controller. */
    private class RecordingSessionLauncher : SessionLauncher {
        val starts = mutableListOf<Pair<String, SessionOrigin>>()
        val stops = mutableListOf<SessionOrigin>()
        val confirmedFor = mutableListOf<SessionAttemptId?>()

        override fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?) {
            starts += macAddress to origin
        }

        override fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId?) {
            stops += origin
            this.confirmedFor += confirmedFor
        }

        val recoveriesStopped = mutableListOf<SessionAttemptId>()

        override fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId) {
            recoveriesStopped += attempt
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
                ),
                attempt = SessionAttemptId.next()
            )
        )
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

    private fun TestScope.crashController(sms: MockSmsSender) = CrashAlertController(
        alertScope = backgroundScope,
        smsSender = sms,
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
    )
}
