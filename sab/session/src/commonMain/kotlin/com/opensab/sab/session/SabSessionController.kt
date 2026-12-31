package com.opensab.sab.session

import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import com.opensab.sab.session.ble.LinkPreparation
import com.opensab.sab.session.ble.prepare
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlinx.coroutines.cancel
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Owner of every [SabSession] and of [SabSessionState].
 *
 * [SessionCommand]s are serialized from one logical thread: [processCommands] drains [commands] one
 * at a time, but a [SessionCommand.Start] never blocks that loop behind a bond that can take up to
 * 30 seconds — the bond-link-pipeline attempt runs as a child of the controller's own scope
 * ([attemptJob]), so a [SessionCommand.Disconnect] arriving mid-bond cancels that job directly and
 * the next queued command is already being handled.
 *
 * Closes are serialized on the same loop: a [SabSession.requestClose] (link loss) and a failed
 * attempt enqueue a [Work.Close] instead of closing where they run, so a START queued behind a close
 * only opens once the old session has logged `closed in`.
 *
 * **Owner of the retry after a failed connection**: this class, and the same loop. An attempt that
 * fails once the motorcycle is bonded (the link would not open, or the pipeline broke) is tried again
 * as [reconnect] allows, but only while [presence] says the motorcycle is still linked: a timeout
 * alone does not say it is there. A [FinalSessionFailure] is never tried again. The wait is one
 * [PendingRetry] with one timer on [scope]; a
 * [SessionCommand.Disconnect], a new [SessionCommand.Start] or the motorcycle leaving ends it, and the
 * retry opens its session from the loop like any START, so there are never two.
 *
 * **Owner of the recovery of a lost link** too, when [recovery] allows one. The session that lost it is
 * closed for good and another one opens the normal way, with the same attempt, for as long as the window
 * lasts. From the loss to the end [state] says Connecting with `recovering`, never Disconnected, and
 * [idle] stays quiet. There is one [PendingRecovery] at most, and never a retry at the same time.
 *
 * Every state it publishes names the attempt it belongs to. A [SessionCommand.Start] for a motorcycle
 * that is already being connected joins that attempt and gives it its own name, so whoever asked last
 * is the one who follows it.
 *
 * The one way into a session: `SabConnectionService` submits what the receiver, the scanner and the
 * dashboard ask for through `SessionLauncher`, and nothing else in the app can open or close a
 * session or publish its state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SabSessionController(
    private val bonder: LinkPreparation,
    private val links: LinkOpener,
    private val pipeline: SessionPipeline,
    private val participants: List<SessionParticipant>,
    private val parent: CoroutineContext,
    private val stallThreshold: Duration?,
    private val reconnect: ReconnectPolicy,
    private val presence: VehiclePresence,
    /** Whether an alert is up, which a disconnect a person confirmed before it must not go over. */
    private val alertOngoing: () -> Boolean,
    /** What a lost link becomes once connected. */
    private val recovery: LinkRecoveryPolicy = LinkRecoveryPolicy.NONE,
    /** Measures the deadlines of a recovery. The waits themselves are those of the dispatcher in [parent]. */
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : SabSessions {

    private val _state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    override val state: StateFlow<SabSessionState> = _state.asStateFlow()

    /** Never holds the loop back: whoever is that far behind only loses attempts long gone. */
    private val _abandoned = MutableSharedFlow<SessionAttemptId>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val abandoned: SharedFlow<SessionAttemptId> = _abandoned.asSharedFlow()

    private val _failure = MutableStateFlow<SessionFailure?>(null)
    override val failure: StateFlow<SessionFailure?> = _failure.asStateFlow()

    /** Compared and cleared in one step: it comes from the UI, and the next failure may be arriving. */
    override fun dismissFailure(attempt: SessionAttemptId) =
        _failure.update { shown -> shown?.takeIf { it.attempt != attempt } }

    /** Replayed, for whoever was not there: the service that listens comes and goes with the sessions. */
    private val _ends = MutableSharedFlow<SessionEnd>(replay = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val ends: SharedFlow<SessionEnd> = _ends.asSharedFlow()

    override val activeLink: ActiveLink?
        get() = liveSession?.takeIf { it.established }?.let { ActiveLink(it.macAddress, it.id) }

    override fun isRecovering(macAddress: String): Boolean =
        ongoing?.lost?.macAddress.equals(macAddress, ignoreCase = true)

    override fun reportLinkLost(link: ActiveLink) {
        commands.trySend(Work.LinkLost(link.sessionId, timeSource.markNow()))
    }

    override suspend fun reportLinkPresent(macAddress: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        if (commands.trySend(Work.LinkPresent(macAddress, answer)).isFailure) return false
        return withTimeoutOrNull(LINK_PRESENT_LIMIT) { answer.await() } ?: false
    }

    private val _idle = MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The `startId` of the last command, whenever nothing is live or pending. A slow reader can miss one,
     * but never the last: only that one stops the service.
     */
    val idle: SharedFlow<Int> = _idle.asSharedFlow()

    /** The controller's own logical thread. A fresh root, not a child of [parent]'s job. */
    private val scope = CoroutineScope(parent + SupervisorJob())
    private val commands = Channel<Work>(Channel.UNLIMITED)

    /** What [processCommands] drains: the commands callers submit, and the closes sessions request. */
    private sealed interface Work {
        data class Submitted(val command: SessionCommand) : Work
        data class Close(
            val session: SabSession,
            val reason: CloseReason,
            val failure: Throwable? = null,
            val retriable: Boolean = false,
            /** When it was asked for: the loop can take a while to get here. */
            val at: TimeMark
        ) : Work
        data class RetryDue(val retry: PendingRetry) : Work
        data class VehicleLeft(val retry: PendingRetry) : Work
        data class RecoveryDue(val recovery: PendingRecovery) : Work
        data class WindowExpired(val recovery: PendingRecovery) : Work
        data class LinkLost(val sessionId: Long, val at: TimeMark) : Work
        class LinkPresent(val macAddress: String, val answer: CompletableDeferred<Boolean>) : Work
    }

    /** The wait between a failed attempt and the next one. Compared by identity, never by value. */
    private class PendingRetry(
        val sessionId: Long,
        val macAddress: String,
        val origin: SessionOrigin,
        val attempt: SessionAttemptId,
        val attemptOrigin: SessionOrigin,
        val number: Int,
        val cause: Throwable
    ) {
        @Volatile
        var timer: Job? = null
    }

    /**
     * From the loss of a link to the end of the search for it: waiting for the next attempt or in the
     * middle of one, which is then [liveSession]. Compared by identity, never by value.
     */
    private class PendingRecovery(
        val lost: SabSession,
        val deadline: TimeMark,
        @Volatile var attempt: SessionAttemptId,
        @Volatile var attemptOrigin: SessionOrigin
    ) {
        /** The session of the attempt under way, or null between two. Under [recoveryLock]. */
        var trying: SabSession? = null

        /** Whether [trying] has a link, and so is left to finish whatever the hour. Under [recoveryLock]. */
        var linked = false

        /** The last session opened for it, [lost] included. */
        var lastSessionId = lost.id

        /** Whether somebody asked for this motorcycle since, and is waiting on the outcome. */
        @Volatile
        var joined = false

        /** Set once and under [recoveryLock], by whoever comes first: the session restored, or the end. */
        @Volatile
        var decided = false

        /** Whether somebody gave up on it, so it can no longer be restored. Under [recoveryLock]. */
        var stopped = false
            private set

        /** False if it was decided first. Under [recoveryLock]. */
        fun stop(): Boolean {
            if (!decided) stopped = true
            return stopped
        }

        var expiry: Job? = null
        var grace: Job? = null
        var next: Job? = null

        fun cancelTimers() {
            grace?.cancel()
            expiry?.cancel()
            next?.cancel()
        }
    }

    /** A session that took the place of a lost one. If it drops too soon it goes on with the same [deadline]. */
    private class Restored(val session: SabSession, val deadline: TimeMark, val at: TimeMark)

    /**
     * The one live session — mid-attempt, connected, or being replaced. `null` between sessions.
     * Written only by [processCommands]; `@Volatile` because [runAttempt] reads it from [attemptJob].
     * The "check the identity, then null it" pattern is what makes only the first arrival win a race
     * between a [SessionCommand.Disconnect] and a spontaneous link loss.
     */
    @Volatile
    private var liveSession: SabSession? = null

    /**
     * The bond-link-pipeline attempt for [liveSession], running on [scope] — never on
     * `session.scope` itself: [runAttempt]'s own failure branch calls [SabSession.close], which
     * cancels and joins `session.scope`, and a coroutine cannot join a job it is a child of without
     * cancelling itself out from under that very call. Cancelled by [closeAndPublishDisconnected]
     * before it closes the session it belongs to, so a [SessionCommand.Disconnect] mid-bond
     * interrupts [bonder] or [links] the same way closing interrupts anything already registered
     * with [SabSession.onClose].
     */
    @Volatile
    private var attemptJob: Job? = null

    /** Whether [SessionPipeline.prepare] was called since the last release. Set by the attempt, cleared by the loop. */
    @Volatile
    private var pipelinePrepared = false

    /** The one pending retry, or null. Written only by [processCommands]; no session is live while it is set. */
    private var pendingRetry: PendingRetry? = null

    /** The last recovery, decided or not: read it through [ongoing]. Written only by [processCommands]. */
    @Volatile
    private var lastRecovery: PendingRecovery? = null

    private val ongoing: PendingRecovery? get() = lastRecovery?.takeUnless { it.decided }

    @Volatile
    private var restored: Restored? = null

    /**
     * The link, the grace, the end of the window and the restored session come from different threads.
     * [tell] runs under it too, so that what a recovery came to is told once and in order.
     */
    private val recoveryLock = SessionLock()

    /** Retries spent since the last accepted START. Written only by [processCommands]. */
    private var retriesUsed = 0

    // Only the serialized command loop opens a session.
    private var nextSessionId = 1L

    /** A START joining a session and that session publishing a state run on different coroutines. */
    private val stampLock = SessionLock()

    @Volatile
    private var lastStartId: Int = 0

    /** Every order but the ones that ask to be the first. Only on [processCommands]. */
    private var ordersAccepted = 0

    private val commandLoop = scope.launch { processCommands() }

    /** End an isolated owner permanently. Normal disconnects reuse the same owner. */
    suspend fun shutdown() {
        commands.close()
        commandLoop.join()
        scope.cancel()
    }

    /** Never suspends and never blocks: the caller (UI thread, receiver, service) fires and forgets. */
    fun submit(command: SessionCommand) {
        commands.trySend(Work.Submitted(command))
    }

    private suspend fun processCommands() {
        for (work in commands) {
            when (work) {
                is Work.Submitted -> handleCommand(work.command)
                is Work.Close -> handleClose(work)
                is Work.RetryDue -> handleRetryDue(work.retry)
                is Work.VehicleLeft -> handleVehicleLeft(work.retry)
                is Work.RecoveryDue -> handleRecoveryDue(work.recovery)
                is Work.WindowExpired -> handleWindowExpired(work.recovery)
                is Work.LinkLost -> handleLinkLost(work)
                is Work.LinkPresent -> work.answer.complete(handleLinkPresent(work.macAddress))
            }
            releasePipeline()
            checkIdle()
        }
        // No callback can enqueue more work after close. Drain resources on this same loop.
        if (cancelPendingRetry(SessionEndCause.SHUTDOWN)) _state.value = SabSessionState.Disconnected
        end(CloseReason.DISCONNECT, SessionEndCause.SHUTDOWN)
        releasePipeline()
    }

    private suspend fun handleCommand(command: SessionCommand) {
        val (kind, origin, startId) = when (command) {
            is SessionCommand.Start -> Triple("START", command.origin, command.startId)
            is SessionCommand.Disconnect -> Triple("DISCONNECT", command.origin, command.startId)
            is SessionCommand.StopRecovering -> Triple("STOP_RECOVERING", command.origin, command.startId)
        }
        lastStartId = startId
        Log.i("Session command %s from %s (startId=%d)", kind, origin, startId)
        if (command !is SessionCommand.Start || !command.onlyIfFirst) {
            ordersAccepted++
        } else if (ordersAccepted > 0) {
            // Not even to join: whatever came of those orders, somebody has already decided.
            Log.i("Session command %s ignored: %s", kind, "it asked to be the first, and it is not")
            return
        }
        when (command) {
            is SessionCommand.Start -> handleStart(command)
            is SessionCommand.Disconnect -> handleDisconnect(command.confirmedFor)
            is SessionCommand.StopRecovering -> handleStopRecovering(command.attempt)
        }
    }

    private suspend fun handleStart(command: SessionCommand.Start) {
        val current = liveSession
        val recovering = ongoing
        val busyWith = current?.macAddress ?: recovering?.lost?.macAddress
        if (busyWith != null) {
            if (busyWith.equals(command.macAddress, ignoreCase = true)) {
                Log.i(
                    "Session command %s ignored: %s",
                    "START",
                    "already live or connecting for ${DeviceAlias.of(command.macAddress)}"
                )
                join(current, recovering, command.attempt, command.origin)
                if (current == null && recovering != null) tryAgain(recovering)
                return
            }
            end(CloseReason.REPLACED, SessionEndCause.REPLACED)
        }
        if (cancelPendingRetry(SessionEndCause.REPLACED)) {
            Log.i("Pending retry dropped: a START for %s arrived first", DeviceAlias.of(command.macAddress))
        }
        retriesUsed = 0
        _failure.value = null
        openSession(command.macAddress, command.origin, command.attempt ?: SessionAttemptId.next(), command.origin)
    }

    /** Only until it is connected: from then on its name is what a disconnect is confirmed for. */
    private fun join(
        session: SabSession?,
        recovering: PendingRecovery?,
        attempt: SessionAttemptId?,
        origin: SessionOrigin
    ): Unit = stampLock.guarded {
        val shown = _state.value
        if (attempt == null || shown is SabSessionState.Connected) return
        session?.attempt = attempt
        session?.attemptOrigin = origin
        recovering?.attempt = attempt
        recovering?.attemptOrigin = origin
        recovering?.joined = true
        if (shown is SabSessionState.Connecting) _state.value = shown.copy(attempt = attempt)
    }

    private fun publish(session: SabSession, state: (SessionAttemptId) -> SabSessionState) = stampLock.guarded {
        _state.value = state(session.attempt)
    }

    /** The failure first, so whoever reacts to the state already finds whose it was. */
    private fun publishFailure(
        sessionId: Long,
        macAddress: String,
        origin: SessionOrigin,
        cause: Throwable,
        attempt: SessionAttemptId,
        afterConnected: Boolean = false
    ) {
        _ends.tryEmit(SessionEnd(sessionId, macAddress, SessionEndCause.FAILED))
        _failure.value = SessionFailure(macAddress, origin, cause, attempt, afterConnected)
        _state.value = SabSessionState.Error(cause, attempt)
    }

    private fun openSession(
        macAddress: String,
        origin: SessionOrigin,
        attempt: SessionAttemptId,
        attemptOrigin: SessionOrigin,
        recovering: PendingRecovery? = null
    ) {
        val session = SabSession(
            id = nextSessionId++,
            macAddress = macAddress,
            origin = origin,
            parent = parent,
            stallThreshold = stallThreshold,
            onCloseRequested = { requested, reason -> requestSessionClose(requested, reason) }
        )
        session.attempt = attempt
        session.attemptOrigin = attemptOrigin
        session.isRecovery = recovering != null
        recoveryLock.guarded {
            recovering?.trying = session
            recovering?.linked = false
            recovering?.lastSessionId = session.id
        }
        liveSession = session
        attemptJob = scope.launch { runAttempt(session, recovering) }
    }

    private suspend fun handleDisconnect(confirmedFor: SessionAttemptId?) {
        if (confirmedFor != null) {
            if ((liveSession?.attempt ?: ongoing?.attempt ?: pendingRetry?.attempt) != confirmedFor) {
                Log.i("Session command %s ignored: %s", "DISCONNECT", "confirmed for a session that is over")
                return
            }
            if (alertOngoing()) {
                Log.w("Session command %s ignored: %s", "DISCONNECT", "an alert started after it was confirmed")
                return
            }
        }
        if (liveSession == null && ongoing == null) {
            if (cancelPendingRetry(SessionEndCause.REQUESTED)) {
                Log.i("Pending retry dropped: disconnect requested")
                _state.value = SabSessionState.Disconnected
                return
            }
            // The receiver's DISCONNECT after a LINK_LOST already closed it.
            Log.i("Session command %s ignored: %s", "DISCONNECT", "no live session")
            return
        }
        end(CloseReason.DISCONNECT, SessionEndCause.REQUESTED)
    }

    /** Never ends a session that is up, not even one that is being restored right now on another thread. */
    private suspend fun handleStopRecovering(attempt: SessionAttemptId) {
        val recovering = ongoing?.takeIf { it.attempt == attempt }
        if (recovering != null && alertOngoing()) {
            Log.w("Session command %s ignored: %s", "STOP_RECOVERING", "an alert started after it was asked for")
            return
        }
        if (recovering == null || !recoveryLock.guarded { recovering.stop() }) {
            Log.i("Session command %s ignored: %s", "STOP_RECOVERING", "that recovery is over")
            return
        }
        end(CloseReason.DISCONNECT, SessionEndCause.REQUESTED)
    }

    /** [SabSession.requestClose] comes back here: the controller is the only class that may close. */
    private fun requestSessionClose(session: SabSession, reason: CloseReason) {
        commands.trySend(Work.Close(session, reason, at = timeSource.markNow()))
    }

    private suspend fun handleClose(close: Work.Close) {
        val session = close.session
        if (liveSession !== session) {
            Log.i("Session command %s ignored: %s", close.reason, "session #${session.id} is not the live one")
            return
        }
        // Until it is over it may still be publishing the session as connected, or restored.
        settleAttempt()
        val recovering = ongoing
        val failure = close.failure
        if (recovering != null) {
            continueRecovery(recovering, close)
        } else if (failure == null) {
            val deadline = recoveryDeadline(close)
            if (deadline == null) end(close.reason, SessionEndCause.LINK_LOST) else recover(session, deadline, lostAt = close.at)
        } else {
            liveSession = null
            session.close(close.reason)
            if (!close.retriable || !scheduleRetry(session, failure)) {
                publishFailure(session.id, session.macAddress, session.attemptOrigin, failure, session.attempt)
            }
        }
    }

    /** Until when to look for the link [close] lost, or null when there is nothing to recover. */
    private fun recoveryDeadline(close: Work.Close): TimeMark? {
        val session = close.session
        if (!recovery.enabled || close.reason != CloseReason.LINK_LOST || !session.established) return null
        val before = restored?.takeIf {
            it.session === session && it.at.elapsedNow() - close.at.elapsedNow() < recovery.stableAfter
        }
        return (before?.deadline ?: (close.at + recovery.window)).takeUnless { it.hasPassedNow() }
    }

    /** Published before anything closes, so that nobody sees the session end. */
    private suspend fun recover(lost: SabSession, deadline: TimeMark, lostAt: TimeMark) {
        Log.w("Link of session #%d lost: recovering it for %d s", lost.id, deadline.left().inWholeSeconds)
        lost.recoveryExpected = true
        val recovering = PendingRecovery(lost, deadline, lost.attempt, lost.attemptOrigin)
        lastRecovery = recovering
        liveSession = null
        publishRecovering(recovering)
        // Before closing, which can take its time: that comes out of the window and of the grace. The loop
        // may still be closing when the grace is over, so telling it does not wait for the loop.
        recovering.grace = scope.launch {
            delay((lostAt + recovery.sideEffectGrace).left())
            recoveryLock.guarded { if (!recovering.decided) tell(recovering, InterruptionOutcome.GRACE_EXPIRED) }
        }
        recovering.expiry = scope.launch {
            delay(deadline.left())
            commands.trySend(Work.WindowExpired(recovering))
        }
        pipeline.announceClosing(lost)
        lost.close(CloseReason.LINK_LOST)
        tryAgain(recovering)
    }

    /** Under [recoveryLock]. */
    private fun tell(recovering: PendingRecovery, outcome: InterruptionOutcome, restoredAs: SabSession? = null) {
        Log.i("Interruption of session #%d: %s", recovering.lost.id, outcome)
        for (participant in participants) {
            try {
                participant.onInterruption(outcome)
            } catch (failure: Exception) {
                Log.w(failure, "Participant %s failed on %s", participant.name, outcome)
            }
        }
        pipeline.announceInterruption(recovering.lost, outcome, restoredAs)
    }

    private fun TimeMark.left(): Duration = (-elapsedNow()).coerceAtLeast(Duration.ZERO)

    private fun publishRecovering(recovering: PendingRecovery) = stampLock.guarded {
        _state.value = SabSessionState.Connecting(ConnectionStep.RECOVERING_LINK, recovering.attempt, recovering = true)
    }

    private suspend fun tryAgain(recovering: PendingRecovery) {
        recovering.next?.cancel()
        if (recovering.deadline.hasPassedNow()) {
            end(CloseReason.LINK_LOST, SessionEndCause.LINK_LOST)
            return
        }
        Log.i("Looking for %s, %d s left", DeviceAlias.of(recovering.lost.macAddress), recovering.deadline.left().inWholeSeconds)
        val lost = recovering.lost
        openSession(lost.macAddress, lost.origin, recovering.attempt, recovering.attemptOrigin, recovering)
    }

    /** An attempt of [recovering] ended without restoring anything. */
    private suspend fun continueRecovery(recovering: PendingRecovery, close: Work.Close) {
        val final = close.failure?.takeIf { it is FinalSessionFailure }
        if (final != null || recovering.deadline.hasPassedNow()) {
            end(close.reason, SessionEndCause.LINK_LOST, final)
            return
        }
        recoveryLock.guarded {
            recovering.trying = null
            recovering.linked = false
        }
        close.session.recoveryExpected = true
        liveSession = null
        publishRecovering(recovering)
        close.session.close(close.reason)
        recovering.next = scope.launch {
            delay(recovery.spacing)
            commands.trySend(Work.RecoveryDue(recovering))
        }
    }

    private suspend fun handleLinkLost(lost: Work.LinkLost) {
        val session = liveSession?.takeIf { it.id == lost.sessionId && it.established }
        if (session == null) {
            Log.i("Lost link ignored: session #%d is not the live one", lost.sessionId)
            return
        }
        handleClose(Work.Close(session, CloseReason.LINK_LOST, at = lost.at))
    }

    /** Whether there is a recovery to take it from here. */
    private suspend fun handleLinkPresent(macAddress: String): Boolean {
        val recovering = ongoing?.takeIf { it.lost.macAddress.equals(macAddress, ignoreCase = true) } ?: return false
        if (liveSession == null) tryAgain(recovering)
        return true
    }

    private suspend fun handleRecoveryDue(recovering: PendingRecovery) {
        if (ongoing === recovering && liveSession == null) tryAgain(recovering)
    }

    private suspend fun handleWindowExpired(recovering: PendingRecovery) {
        if (ongoing !== recovering) return
        if (recoveryLock.guarded { recovering.linked }) {
            Log.i("The window is over, but the link is up: letting this attempt finish")
            return
        }
        end(CloseReason.LINK_LOST, SessionEndCause.LINK_LOST)
    }

    /** Settles [recovering] as over, unless its session was restored first. */
    private fun giveUp(recovering: PendingRecovery) = recoveryLock.guarded {
        if (recovering.decided) return@guarded
        recovering.decided = true
        recovering.cancelTimers()
        tell(recovering, InterruptionOutcome.ENDED)
    }

    /**
     * False if it came too late, and then the session is not to be shown as connected. On the confined
     * dispatcher of [session], with every participant started. Before it is published: a disconnect that
     * comes in between has to find that [session] is already the one everybody goes by.
     */
    private fun restore(recovering: PendingRecovery, session: SabSession): Boolean = recoveryLock.guarded {
        if (recovering.decided || recovering.stopped) return@guarded false
        recovering.decided = true
        recovering.cancelTimers()
        restored = Restored(session, recovering.deadline, timeSource.markNow())
        session.established = true
        tell(recovering, InterruptionOutcome.RESTORED, session)
        true
    }

    private fun linked(recovering: PendingRecovery, session: SabSession) = recoveryLock.guarded {
        if (recovering.trying === session) recovering.linked = true
    }

    /** False when the failure is final: the retries are spent, or the motorcycle is no longer linked. */
    private suspend fun scheduleRetry(failed: SabSession, failure: Throwable): Boolean {
        val number = retriesUsed + 1
        val wait = reconnect.delayBefore(number)
        if (wait == null) {
            if (reconnect.maxRetries > 0) {
                Log.w("Giving up on %s after %d retries", DeviceAlias.of(failed.macAddress), reconnect.maxRetries)
            }
            return false
        }
        if (!presence.linked(failed.macAddress).first()) {
            Log.i("Not retrying %s: the motorcycle is not linked", DeviceAlias.of(failed.macAddress))
            return false
        }
        retriesUsed = number
        val retry = PendingRetry(failed.id, failed.macAddress, failed.origin, failed.attempt, failed.attemptOrigin, number, failure)
        pendingRetry = retry
        _state.value = SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY, failed.attempt)
        Log.i(
            "Retry %d of %d for %s in %d ms, while the motorcycle stays linked",
            number,
            reconnect.maxRetries,
            DeviceAlias.of(failed.macAddress),
            wait.inWholeMilliseconds
        )
        retry.timer = scope.launch {
            val left = withTimeoutOrNull(wait) { presence.linked(retry.macAddress).first { linked -> !linked } }
            commands.trySend(if (left == null) Work.RetryDue(retry) else Work.VehicleLeft(retry))
        }
        return true
    }

    private suspend fun handleRetryDue(retry: PendingRetry) {
        if (pendingRetry !== retry) return
        pendingRetry = null
        if (!presence.linked(retry.macAddress).first()) {
            abandon(retry)
            return
        }
        Log.i("Retry %d of %d for %s starting", retry.number, reconnect.maxRetries, DeviceAlias.of(retry.macAddress))
        openSession(retry.macAddress, retry.origin, retry.attempt, retry.attemptOrigin)
    }

    private fun handleVehicleLeft(retry: PendingRetry) {
        if (pendingRetry !== retry) return
        pendingRetry = null
        abandon(retry)
    }

    private fun abandon(retry: PendingRetry) {
        Log.i("Retry %d for %s abandoned: the motorcycle is no longer linked", retry.number, DeviceAlias.of(retry.macAddress))
        publishFailure(retry.sessionId, retry.macAddress, retry.attemptOrigin, retry.cause, retry.attempt)
    }

    /** True if there was one. Its timer may already have queued its work, which the identity check drops. */
    private fun cancelPendingRetry(cause: SessionEndCause): Boolean {
        val retry = pendingRetry ?: return false
        pendingRetry = null
        retry.timer?.cancel()
        _ends.tryEmit(SessionEnd(retry.sessionId, retry.macAddress, cause))
        _abandoned.tryEmit(retry.attempt)
        return true
    }

    private suspend fun runAttempt(session: SabSession, recovering: PendingRecovery?) {
        var prepared = false
        // Not runCatchingCancellable: a withTimeout inside the pipeline throws a
        // CancellationException into this still-active coroutine, and that one is a failed attempt.
        try {
            // Pairing puts a dialog up, so only for whoever is looking at the phone and asked for it.
            val allowPairing = session.attemptOrigin != SessionOrigin.RECEIVER && !session.isRecovery
            bonder.prepare(SessionPeerId(session.macAddress), allowPairing).getOrThrow()
            prepared = true
            preparePipeline(session)
            val opening = if (recovering == null) {
                links.open(session.macAddress)
            } else {
                links.reopen(session.macAddress, recovering.deadline.left()) { linked(recovering, session) }
            }
            val transport = opening.getOrElse { cause ->
                throw TransportUnreachableException(session.macAddress, cause)
            }
            if (recovering != null) linked(recovering, session)
            val connected = pipeline.open(session, transport) { step ->
                if (liveSession === session) {
                    Log.i("Connection stage: %s", step.name)
                    publish(session) { SabSessionState.Connecting(step, it, recovering = recovering != null) }
                }
            }
            if (liveSession !== session || session.isClosed) return
            session.connected = connected
            val standing = session.confined {
                participants.forEach { participant ->
                    if (liveSession !== session || session.isClosed) return@confined false
                    session.onClose(participant.name) { participant.onSessionClosing(session) }
                    participant.onSessionStarted(session)
                }
                liveSession === session && !session.isClosed && (recovering == null || restore(recovering, session))
            }
            if (!standing || liveSession !== session || session.isClosed) return
            Log.i(
                "SabSession #%d started %d participants: %s",
                session.id,
                participants.size,
                participants.joinToString(", ") { it.name }
            )
            _failure.value = null
            session.established = true
            publish(session) { connected.copy(attempt = it) }
            if (recovering == null) pipeline.announceOpened(session)
        } catch (error: Throwable) {
            if (error.isCancellationOfTheCaller()) throw error
            Log.e(error, "Connection pipeline failed, tearing down partial session")
            val retriable = prepared && error !is FinalSessionFailure
            commands.trySend(Work.Close(session, CloseReason.PIPELINE_FAILED, error, retriable, timeSource.markNow()))
        }
    }

    private suspend fun preparePipeline(session: SabSession) {
        // First: a cancellation halfway leaves something to release too.
        pipelinePrepared = true
        try {
            pipeline.prepare(session)
        } catch (error: Throwable) {
            if (error.isCancellationOfTheCaller()) throw error
            Log.w(error, "The pipeline could not be prepared: connecting all the same")
        }
    }

    /** The only place that releases it. On the loop, so no attempt is running when nothing is live. */
    private fun releasePipeline() {
        if (!pipelinePrepared || !isIdle()) return
        pipelinePrepared = false
        pipeline.release()
    }

    /** Cancels the attempt and waits for it, so that whatever it was about to publish is out. */
    private suspend fun settleAttempt() {
        attemptJob?.cancelAndJoin()
        attemptJob = null
    }

    /**
     * Closes whatever is live and the recovery under way, if any, and publishes that it is over: as an
     * error with [failure], as Disconnected without it. [SessionPipeline.announceClosing], the
     * rider-visible half, only for a session that was ever connected.
     */
    private suspend fun end(reason: CloseReason, cause: SessionEndCause, failure: Throwable? = null) {
        val session = liveSession
        liveSession = null
        settleAttempt()
        // Only now: until the attempt was over it could still restore the session.
        val recovering = ongoing
        if (session == null && recovering == null) return
        if (session?.connected != null) {
            pipeline.announceClosing(session)
        }
        session?.close(reason)
        if (recovering != null) giveUp(recovering)
        val sessionId = session?.id ?: recovering!!.lastSessionId
        val macAddress = session?.macAddress ?: recovering!!.lost.macAddress
        val attempt = session?.attempt ?: recovering!!.attempt
        if (failure != null && recovering != null) {
            publishFailure(
                sessionId, macAddress, recovering.attemptOrigin, failure, attempt, afterConnected = !recovering.joined
            )
            return
        }
        _ends.tryEmit(SessionEnd(sessionId, macAddress, cause))
        _state.value = SabSessionState.Disconnected
        _abandoned.tryEmit(attempt)
    }

    private fun isIdle() = liveSession == null && pendingRetry == null && ongoing == null

    private fun checkIdle() {
        if (isIdle() && commands.isEmpty) {
            _idle.tryEmit(lastStartId)
        }
    }

    private companion object {
        /** Whoever reports that the motorcycle is back has seconds to spare, not more. */
        val LINK_PRESENT_LIMIT = 2.seconds
    }
}
