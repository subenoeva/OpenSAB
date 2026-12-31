package com.opensab.app.debug.scenario

import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.KnownVehicleParticipant
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.LinkOpener
import com.opensab.sab.session.ReconnectPolicy
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionController
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionCommand
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.SessionPipeline
import com.opensab.sab.session.VehiclePresence
import com.opensab.sab.session.ble.DeviceBonder
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.storedProfileResolver
import com.opensab.sab.session.vehicle.BodyStyle
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleRepository
import com.opensab.sab.session.vehicle.defaultVehicleName
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * A session with no motorcycle and no radio: the real [SabSessionController] over scripted leaves,
 * so its transitions, cancellation and retries are the ones the app ships.
 *
 * An attempt stops at every stage (bond the first time, link, then each [ConnectionStep]) until [advance] or [fail]
 * lets it go, which keeps the UI still while somebody looks at it. The only clock is the retry
 * backoff, and it runs on the dispatcher in [context]: a test dispatcher makes it virtual.
 *
 * What outlives a connection is what outlives it in the app: the motorcycle and the rider's profile
 * in [vehicles], which the screen has to share, and the pairing the phone keeps.
 */
class UiScenarioSession(
    context: CoroutineContext,
    val vehicles: VehicleRepository = InMemoryVehicleRepository(),
    alertOngoing: () -> Boolean = { false },
) : SabSessions, SessionLauncher {

    /** Whether the motorcycle is still linked to the phone, which is what allows a retry. */
    val linked = MutableStateFlow(true)

    /** Rendezvous on purpose: an order nobody is waiting for must not leak into the next stage. */
    private val gate = Channel<Result<Unit>>(Channel.RENDEZVOUS)
    private val nextStartId = AtomicInteger(1)

    /** A motorcycle in here skips the bond stage, as `DefaultDeviceBonder` skips pairing it again. */
    private val bonded = mutableSetOf<String>()

    private val controller = SabSessionController(
        bonder = object : DeviceBonder {
            override suspend fun ensureBonded(macAddress: String): Result<Unit> =
                if (macAddress in bonded) {
                    Result.success(Unit)
                } else {
                    gate.receive().onSuccess { bonded += macAddress }
                }
        },
        links = LinkOpener { gate.receive().map { MockGattTransport() } },
        pipeline = GatedPipeline(),
        participants = listOf(KnownVehicleParticipant(vehicles)),
        parent = context,
        stallThreshold = null,
        reconnect = ReconnectPolicy.DEFAULT,
        presence = VehiclePresence { linked },
        alertOngoing = alertOngoing,
    )

    override val state: StateFlow<SabSessionState> = controller.state
    override val abandoned = controller.abandoned
    override val failure = controller.failure
    override fun dismissFailure(attempt: SessionAttemptId) = controller.dismissFailure(attempt)

    override fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?) =
        controller.submit(SessionCommand.Start(macAddress, origin, nextStartId.getAndIncrement(), attempt))

    override fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId?) =
        controller.submit(SessionCommand.Disconnect(origin, nextStartId.getAndIncrement(), confirmedFor))

    override fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId) =
        controller.submit(SessionCommand.StopRecovering(origin, nextStartId.getAndIncrement(), attempt))

    /** Lets the attempt through the stage it is waiting at. Throws if no attempt is waiting. */
    fun advance() = release(Result.success(Unit))

    /** Breaks the attempt at the stage it is waiting at. Throws if no attempt is waiting. */
    fun fail(cause: Throwable) = release(Result.failure(cause))

    private fun release(outcome: Result<Unit>) {
        check(gate.trySend(outcome).isSuccess) { "No connection attempt is waiting" }
    }

    private inner class GatedPipeline : SessionPipeline {
        private val storedProfiles = vehicles.storedProfileResolver()
        private var opened = 0L

        override suspend fun open(
            session: SabSession,
            transport: GattTransport,
            report: (ConnectionStep) -> Unit,
        ): SabSessionState.Connected {
            for (step in ConnectionStep.entries - setOf(ConnectionStep.WAITING_TO_RETRY, ConnectionStep.RECOVERING_LINK)) {
                report(step)
                gate.receive().getOrThrow()
            }
            return SabSessionState.Connected(
                vehicle = readIdentity(session.macAddress),
                session = PreviewMockData.sampleSession1.copy(macAddress = session.macAddress),
            )
        }

        /** Same rules as `DefaultVehicleInfoReader`, with a timestamp that only counts connections. */
        private suspend fun readIdentity(macAddress: String): KnownVehicle {
            val stored = storedProfiles.resolveStoredProfile(macAddress)
            val sample = PreviewMockData.sampleVehicle1
            return sample.copy(
                macAddress = macAddress,
                displayName = stored?.name ?: defaultVehicleName(sample.vehicleInfo.seriesCode),
                lastConnectedTimestamp = sample.lastConnectedTimestamp + ++opened,
                bodyStyle = stored?.bodyStyle ?: BodyStyle.GENERIC,
                clusterDisplay = stored?.clusterDisplay ?: ClusterDisplay.COLOR,
            )
        }

        override fun announceOpened(session: SabSession) = Unit
        override fun announceClosing(session: SabSession) = Unit
    }
}
