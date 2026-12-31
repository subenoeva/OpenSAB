package com.opensab.sab.session

import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.projection.SharedControlPointTest
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** What one attempt meets, in virtual time. The defaults connect at once. */
internal class Attempt(
    val bond: suspend () -> Result<Unit> = { Result.success(Unit) },
    /** Null never answers. */
    val link: Duration? = Duration.ZERO,
    /** After [link], what is left before the opener returns. */
    val discovery: Duration = Duration.ZERO,
    val linkFailure: Throwable? = null,
    val tellsLinked: Boolean = true,
    val assignment: Duration = Duration.ZERO,
    val failure: Throwable? = null,
)

/** The real controller over scripted attempts, with every state, end and abandoned attempt on record. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RecoveryRig(
    private val test: TestScope,
    policy: LinkRecoveryPolicy = LinkRecoveryPolicy.ANDROID,
    reconnect: ReconnectPolicy = ReconnectPolicy.NONE,
    participants: (MutableList<String>) -> List<SessionParticipant> = { emptyList() },
    var alert: Boolean = false,
) {
    val trace = mutableListOf<String>()
    val states = mutableListOf<SabSessionState>()
    val abandoned = mutableListOf<SessionAttemptId>()
    val idles = mutableListOf<Int>()
    val ends = mutableListOf<SessionEnd>()

    /** The state there was when each of [ends] was told. */
    val stateAtEnd = mutableListOf<SabSessionState>()
    val opened = mutableListOf<Long>()

    /** When each reopen was asked for, and with how much of the window. */
    val reopened = mutableListOf<Pair<Long, Duration>>()
    val cancelledLinks = mutableListOf<Long>()
    val sessions = mutableListOf<SabSession>()

    /** Taken in order; once empty, every attempt connects at once. */
    val script = ArrayDeque<Attempt>()
    var afterScript: () -> Attempt = { Attempt() }
    private var current = Attempt()

    /** The order of what comes before a session and after the last one, apart from [trace]. */
    val lifetime = mutableListOf<String>()
    val stateAtRelease = mutableListOf<SabSessionState>()

    /** What each preparation of the pipeline does, first in first out. */
    val preparations = ArrayDeque<suspend () -> Unit>()

    /** Runs as the last of the pipeline, with the session about to be handed to the participants. */
    var onSession: (SabSession) -> Unit = {}

    /** Makes the next attempt fail with [participantFailure] once its participants have started. */
    var failParticipants = false
    var participantFailure: Throwable = IllegalStateException()
    var onRestored: () -> Unit = {}
    var onEnd: () -> Unit = {}

    private val saboteur = object : SessionParticipant {
        override val name = "saboteur"

        override fun onSessionStarted(session: SabSession) {
            if (!failParticipants) return
            failParticipants = false
            throw participantFailure
        }

        override fun onSessionClosing(session: SabSession) = Unit
    }

    private val links = object : LinkOpener {
        override suspend fun open(macAddress: String): Result<GattTransport> {
            opened += test.testScheduler.currentTime
            return answer {}
        }

        override suspend fun reopen(macAddress: String, window: Duration, onLinked: () -> Unit): Result<GattTransport> {
            trace += "reopen"
            reopened += test.testScheduler.currentTime to window
            return answer(onLinked)
        }

        private suspend fun answer(onLinked: () -> Unit): Result<GattTransport> {
            val attempt = current
            lifetime += "link"
            try {
                delay(attempt.link ?: awaitCancellation())
                attempt.linkFailure?.let { return Result.failure(it) }
                if (attempt.tellsLinked) onLinked()
                delay(attempt.discovery)
            } catch (cancelled: CancellationException) {
                cancelledLinks += test.testScheduler.currentTime
                throw cancelled
            }
            return Result.success(SharedControlPointTest.FakeControlPoint())
        }
    }

    private val pipeline = object : SessionPipeline {
        override suspend fun prepare(session: SabSession) {
            lifetime += "prepare"
            preparations.removeFirstOrNull()?.invoke()
        }

        override fun release() {
            lifetime += "release"
            stateAtRelease += state
        }

        override suspend fun open(
            session: SabSession,
            transport: GattTransport,
            report: (ConnectionStep) -> Unit
        ): SabSessionState.Connected {
            val attempt = current
            sessions += session
            lifetime += "open"
            session.onClose("trace") { trace += "close #${session.id}" }
            report(ConnectionStep.ESTABLISHING_SECURITY)
            report(ConnectionStep.RUNNING_ASSIGNMENT)
            delay(attempt.assignment)
            attempt.failure?.let { throw it }
            onSession(session)
            return SabSessionState.Connected(vehicle(session.macAddress), fixtureSecuritySession())
        }

        override fun announceOpened(session: SabSession) {
            trace += "opened #${session.id}"
        }

        override fun announceClosing(session: SabSession) {
            trace += "closing #${session.id}"
        }

        override fun announceInterruption(session: SabSession, outcome: InterruptionOutcome, restoredAs: SabSession?) {
            trace += "$outcome #${session.id}" + restoredAs?.let { " as #${it.id}" }.orEmpty()
            if (outcome == InterruptionOutcome.RESTORED) onRestored()
        }
    }

    val controller = SabSessionController(
        preparationForTest {
            current = script.removeFirstOrNull() ?: afterScript()
            trace += "bond"
            lifetime += "bond"
            current.bond()
        },
        links, pipeline, participants(trace) + saboteur, test.coroutineContext, null, reconnect,
        VehiclePresence { MutableStateFlow(true) }, { alert }, policy, test.testScheduler.timeSource
    )

    init {
        // Unconfined, so that no state is lost to conflation.
        val now = UnconfinedTestDispatcher(test.testScheduler)
        test.backgroundScope.launch(now, CoroutineStart.UNDISPATCHED) { controller.state.collect { states += it } }
        test.backgroundScope.launch(now, CoroutineStart.UNDISPATCHED) { controller.abandoned.collect { abandoned += it } }
        test.backgroundScope.launch(now, CoroutineStart.UNDISPATCHED) { controller.idle.collect { idles += it } }
        test.backgroundScope.launch(now, CoroutineStart.UNDISPATCHED) {
            controller.ends.collect { ends += it; stateAtEnd += controller.state.value; onEnd() }
        }
    }

    val state: SabSessionState get() = controller.state.value
    val session get() = sessions.last()
    val now get() = test.testScheduler.currentTime
    private var startId = 0

    fun start(
        mac: String = MAC,
        origin: SessionOrigin = SessionOrigin.RECEIVER,
        attempt: SessionAttemptId? = SessionAttemptId.next()
    ): SessionAttemptId? {
        controller.submit(SessionCommand.Start(mac, origin, ++startId, attempt))
        test.runCurrent()
        return attempt
    }

    /** What a process that has just begun asks for. Returns its start id. */
    fun startIfFirst(mac: String): Int {
        controller.submit(SessionCommand.Start(mac, SessionOrigin.RECEIVER, ++startId, onlyIfFirst = true))
        test.runCurrent()
        return startId
    }

    fun disconnect(confirmedFor: SessionAttemptId? = null) {
        controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, ++startId, confirmedFor))
        test.runCurrent()
    }

    fun stopRecovering(attempt: SessionAttemptId) {
        controller.submit(SessionCommand.StopRecovering(SessionOrigin.DASHBOARD, ++startId, attempt))
        test.runCurrent()
    }

    fun loseLink(of: SabSession = session) {
        of.requestClose(CloseReason.LINK_LOST)
        test.runCurrent()
    }

    fun pass(duration: Duration) {
        test.advanceTimeBy(duration)
        test.runCurrent()
    }

    /** To [millis] since the start of the test. */
    fun waitUntil(millis: Long) = pass((millis - now).milliseconds)

    /** Everything the controller launched has to be over, or `runTest` waits for it. */
    suspend fun shutdown() = controller.shutdown()

    companion object {
        const val MAC = "02:00:00:00:00:AB"
        const val OTHER = "02:00:00:00:00:CD"

        fun vehicle(mac: String) = KnownVehicle(
            macAddress = mac,
            displayName = "test",
            vehicleInfo = VehicleInformation(1, byteArrayOf(1), SwitchType.TYPE_B, 1, "0536", DestinationId.EU),
            lastConnectedTimestamp = 0
        )
    }
}
