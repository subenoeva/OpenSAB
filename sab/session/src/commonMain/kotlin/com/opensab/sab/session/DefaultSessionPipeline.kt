package com.opensab.sab.session

import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.AssignmentReport
import com.opensab.sab.protocol.assignment.ColorRegistrationPolicy
import com.opensab.sab.session.ble.GattIds as SabGattUuids
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.assignment.AssignmentManager
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattTransport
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
import com.opensab.sab.session.projection.welcomeScreen
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import com.opensab.sab.session.vehicle.VehicleInfoReader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

class DefaultSessionPipeline(
    private val sessionManager: SecuritySessionManager,
    private val vehicleReader: VehicleInfoReader,
    private val assignmentManager: AssignmentManager,
    private val inputDispatcher: InputDispatcher,
    private val screenProjector: ScreenProjector,
    private val requestIdGenerator: RequestIdGenerator,
    private val capabilitiesHolder: VehicleCapabilitiesHolder,
    private val controlPointGateway: ControlPointGateway,
    private val sabModeWatchdog: SabModeWatchdog,
    private val sabModeRetry: SabModeRetry,
    /**
     * Told when the session-opening wait for the 0x09 runs out. The watchdog owns the wait; this is
     * only where its verdict leaves the session layer for whoever shows it to the rider.
     */
    private val onSabModeNotGranted: () -> Unit,
    /** Read once per session, at open: a change with the session live applies to the next one. */
    private val sabModeFallbacks: suspend () -> SabModeFallbacks,
    private val activeIndicatorsPublisher: ActiveIndicatorsPublisher?,
    private val ctsServer: CtsServer?,
    /** Read once per attempt, before it links: turned off with a session live, the clock stops when that ends. */
    private val clockSyncEnabled: suspend () -> Boolean,
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val announcer: SessionAnnouncer?,
    private val storedProfileResolver: StoredVehicleProfileResolver?,
    /** Null closes the session without writing anything to the cluster. */
    private val farewell: SessionFarewell? = null,
    /** The word under the name on the welcome, read as it is written. Null greets no cluster. */
    private val welcomeText: (() -> String)? = null
) : SessionPipeline {

    override fun announceOpened(session: SabSession) {
        announcer?.announceOpened(session)
    }

    private fun logAssignment(report: AssignmentReport) {
        val summary = "Assignment: %d of %d accepted, %d resent, degraded=%s, unconfirmed essentials=%s"
        val args = arrayOf<Any?>(
            report.accepted, report.written, report.resent, report.degraded, report.unconfirmedEssentials
        )
        if (report.isClean) Log.i(summary, *args) else Log.w(summary, *args)
    }

    override fun announceClosing(session: SabSession) {
        announcer?.announceClosing(session)
        Log.i("Disconnecting OpenSAB session and stopping all adapters")
    }

    override fun announceInterruption(session: SabSession, outcome: InterruptionOutcome, restoredAs: SabSession?) {
        announcer?.announceInterruption(session, outcome, restoredAs)
    }

    /** The clock server: a cluster that links before it is there finds no clock and does not ask again. */
    override suspend fun prepare(session: SabSession) {
        if (ctsServer == null || !clockSyncEnabled()) return
        ctsServer.start()
        if (!ctsServer.awaitReady(1.seconds)) Log.w("The clock service is not ready: connecting without it")
    }

    override fun release() {
        ctsServer?.stop()
    }

    override suspend fun open(
        session: SabSession,
        transport: GattTransport,
        report: (ConnectionStep) -> Unit
    ): SabSessionState.Connected {
        val scope = session.scope
        val macAddress = session.macAddress
        Log.i("Starting OpenSAB connection pipeline for ${DeviceAlias.of(macAddress)}")

        session.onClose("indicators") { activeIndicatorsPublisher?.forget() }
        session.onClose("transport") { transport.disconnect() }

        if (transport.supportsMtuRequest) {
            report(ConnectionStep.NEGOTIATING_MTU)
            if (transport.negotiatedMtu < SabGattUuids.TARGET_MTU) {
                transport.requestMtu(SabGattUuids.TARGET_MTU)
            }
        }

        report(ConnectionStep.ESTABLISHING_SECURITY)
        val securitySession = sessionManager.establishSession(macAddress, transport).getOrThrow()

        report(ConnectionStep.READING_VEHICLE_IDENTITY)
        val stored = storedProfileResolver?.resolveStoredProfile(macAddress)
        val vehicle = vehicleReader
            .readVehicleIdentity(macAddress, transport, stored = stored)
            .getOrThrow()

        capabilitiesHolder.adopt(vehicle)
        session.onClose("capabilities") { capabilitiesHolder.reset() }

        // Arm every notification channel before anything is written to the BTU.
        report(ConnectionStep.ARMING_CHANNELS)
        controlPointGateway.start(transport, scope)
        session.onClose("gateway") { controlPointGateway.stop() }
        inputDispatcher.startListening(transport, scope, recovering = session.isRecovery)
        session.onClose("input") { inputDispatcher.stopListening() }

        report(ConnectionStep.RUNNING_ASSIGNMENT)
        val colorsNeeded = ColorRegistrationPolicy.isNeeded(vehicle.vehicleInfo)
        val assignment = assignmentManager.executeAssignment(transport, scope, colorsNeeded).getOrThrow()
        logAssignment(assignment)

        report(ConnectionStep.STARTING_ADAPTERS)
        screenProjector.start(transport, inputDispatcher.currentMode, scope)
        session.onClose("projector") { screenProjector.stop() }
        // What is registered from here on is undone before the farewell, and what came before, after it.
        farewell?.let { session.onCloseWithReason("farewell") { reason -> it.say(session, transport, reason) } }

        val link = LiveSessionLink(session = session, transport = transport)
        liveLinkHolder.set(link)
        session.onClose("live-link") { liveLinkHolder.clear(link) }

        // Request SAB_MODE proactively and watch for the grant
        val requestSabMode: suspend () -> Unit = {
            inputDispatcher.requestSabMode(transport, requestIdGenerator.nextId()).onFailure { error ->
                Log.w(error, "SAB_MODE request did not succeed; continuing connection pipeline")
            }
        }
        val fallbacks = sabModeFallbacks()
        // The welcome is on for everybody by default, so it is no sign of a rider who has been trying things.
        if (fallbacks.copy(welcome = WelcomePolicy.OFF) != SabModeFallbacks()) {
            Log.w("SAB_MODE fallbacks enabled for this session: %s", fallbacks)
        }
        Log.i("SAB_MODE welcome for this session: %s", fallbacks.welcome)
        val welcome: (suspend () -> Unit)? = welcomeText?.let { text ->
            suspend {
                val _ = screenProjector.showWelcome(welcomeScreen(requestIdGenerator.nextId(), text())).getOrThrow()
            }
        }
        val retryJob = sabModeRetry.requestUntilGranted(
            mode = inputDispatcher.currentMode,
            modeNotifications = inputDispatcher.events
                .filterIsInstance<HandlebarEvent.ModeChanged>()
                .map { it.mode },
            scope = scope,
            fallbacks = fallbacks,
            request = requestSabMode,
            hasGranted = inputDispatcher::hasGrantedThisSession,
            welcome = welcome,
            assumeGranted = { inputDispatcher.assumeSabMode() }
        )
        // The scope outlives the close actions, and this would ask for the screen in the middle of them.
        session.onClose("sab-mode-retry") { retryJob.cancel() }
        val hasGranted = inputDispatcher::hasGrantedThisSession
        val onOverdue = {
            Log.w("SAB_MODE handover timed out, blind projection active")
            onSabModeNotGranted()
        }
        val watchdogJob = if (welcome != null && fallbacks.welcome != WelcomePolicy.OFF) {
            sabModeWatchdog.start(inputDispatcher.currentMode, scope, retryJob, hasGranted, onOverdue)
        } else {
            sabModeWatchdog.start(inputDispatcher.currentMode, scope, hasGranted, onOverdue)
        }
        link.watchdogJob.set(watchdogJob)
        session.onClose("watchdog") { link.watchdogJob.getAndSet(null)?.cancel() }

        // Periodic BLE keepalive
        val keepaliveJob = scope.launch {
            while (isActive) {
                delay(5.seconds)
                if (transport.connectionState.value is BleConnectionState.Connected) {
                    activeIndicatorsPublisher?.refresh()
                }
            }
        }
        session.onClose("keepalive") { keepaliveJob.cancel() }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.connectionState.collect { state ->
                if (state is BleConnectionState.Disconnected) {
                    Log.i("Spontaneous BLE disconnection detected, requesting session close")
                    session.requestClose(CloseReason.LINK_LOST)
                }
            }
        }

        check(transport.connectionState.value is BleConnectionState.Connected) { "BLE link lost during startup" }
        val connected = SabSessionState.Connected(vehicle = vehicle, session = securitySession)
        session.connected = connected
        Log.i("OpenSAB connected successfully to ${DeviceAlias.of(macAddress)}")
        return connected
    }
}
