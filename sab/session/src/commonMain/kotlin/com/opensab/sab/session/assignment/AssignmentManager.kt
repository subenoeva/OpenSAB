package com.opensab.sab.session.assignment

import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.AssignmentBuilder
import com.opensab.sab.protocol.assignment.AssignmentRecord
import com.opensab.sab.protocol.assignment.AssignmentReport
import com.opensab.sab.protocol.assignment.AssignmentResult
import com.opensab.sab.protocol.assignment.AssignmentResultParser
import com.opensab.sab.protocol.assignment.AssignmentStatus
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SessionLock
import com.opensab.sab.session.ble.GattIds as SabGattUuids
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

interface AssignmentManager {
    suspend fun executeAssignment(
        transport: GattTransport,
        scope: CoroutineScope,
        colorRegistrationNeeded: Boolean = true
    ): Result<AssignmentReport>
}

/** What a notification says to the record in flight. */
private sealed interface Signal {
    class Answer(val result: AssignmentResult) : Signal

    /** It names the record, and nothing else in it can be read. */
    data object Malformed : Signal
}

/** The one record waiting for its answer. Each signal is taken once, so none can answer two sends. */
private class InFlight(val recordType: Int, val requestId: Int) {
    val signals = Channel<Signal>(Channel.UNLIMITED)

    /**
     * Empties the channel, so that nothing left over passes for the answer to the next send. An answer
     * that settles the record is still good whichever send it is for, because the bytes are the same.
     */
    fun takeLeftover(): AssignmentResult? = generateSequence { signals.tryReceive().getOrNull() }
        .filterIsInstance<Signal.Answer>()
        .map { it.result }
        .toList()
        .firstOrNull { it.isFinal }
}

/** One record of the batch and the last thing the BTU said about it. */
private class Entry(record: AssignmentRecord) {
    val payload: ByteArray = record.encode()

    /** Set only on the records that give the session its handlebar and its mode changes. */
    val essential: FunctionId? = (record as? AssignmentRecord.Function)?.functionId?.takeIf { it in ESSENTIALS }
    val recordType: Int = payload[0].toInt()
    val requestId: Int = checkNotNull(record.requestId) { "Missing assignment request ID" }.toInt()
    var sends = 0
    var answer: AssignmentResult? = null

    val isSettled: Boolean get() = answer?.isFinal == true
    val isAccepted: Boolean get() = answer?.status?.isAccepted == true

    /** For silence and for "not confirmed", but not for a status nobody knows. */
    val isWorthAskingAgain: Boolean get() = answer == null || answer?.status == AssignmentStatus.NOT_CONFIRMED

    fun isAnsweredBy(result: AssignmentResult) = result.recordType == recordType && result.requestId == requestId

    private companion object {
        val ESSENTIALS = setOf(
            FunctionId.MODE_SAB,
            FunctionId.MODE_HU,
            FunctionId.PREVIOUS,
            FunctionId.NEXT,
            FunctionId.BACK,
            FunctionId.SELECT,
            FunctionId.MENU
        )
    }
}

private val AssignmentResult.isRefusal: Boolean
    get() = status == AssignmentStatus.INVALID_ID || status == AssignmentStatus.INVALID_PARAMETERS

private val AssignmentResult.isFinal: Boolean get() = status.isAccepted || isRefusal

/** One wait for an answer. A [degraded] one is short, and is for a record that is sent only once. */
private class Wait(val limit: Duration, val degraded: Boolean)

/**
 * The records and how patient to be with them. Shared by the coroutine that writes and the one that
 * collects, hence the lock.
 *
 * The BTU drops a link that does nothing useful for about 39 s, so when [bounded] neither a mute one nor
 * a slow one may hold the batch for that long. After three unanswered sends in a row, or once the budget
 * is spent, each record is sent once and waited for briefly. Any answer brings the full wait back while
 * there is budget left.
 */
private class Batch(
    sequence: List<AssignmentRecord>,
    private val resultTimeout: Duration,
    private val bounded: Boolean
) {
    private val lock = SessionLock()
    private val entries = sequence.map(::Entry)
    private var inFlight: InFlight? = null
    private var closed = false
    private var budget = CONFIRMED_WAIT_BUDGET
    private var silences = 0
    private var hasDegraded = false

    val isDegraded: Boolean
        get() = lock.guarded { bounded && (budget <= Duration.ZERO || silences >= SILENT_ATTEMPTS) }

    /** Whether it ever was, for the report. */
    val everDegraded: Boolean get() = lock.guarded { hasDegraded }

    fun nextWait(): Wait = lock.guarded {
        when {
            !bounded -> Wait(resultTimeout, degraded = false)
            isDegraded -> Wait(minOf(DEGRADED_TIMEOUT, resultTimeout), degraded = true)
            else -> Wait(minOf(resultTimeout, budget), degraded = false)
        }
    }

    /** A full wait whatever the silence, because the budget pays for it. */
    fun lastWait(): Wait = lock.guarded { Wait(minOf(resultTimeout, budget), degraded = false) }

    /**
     * An essential the degraded mode gave up on early gets one more send, unless there is no budget for
     * it or nothing else was answered: a mute BTU will not answer this one either.
     */
    fun deservesLastSend(entry: Entry, attempts: Int): Boolean = lock.guarded {
        entry.essential != null && entry.isWorthAskingAgain && entry.sends < attempts &&
            budget > Duration.ZERO && entries.any { it !== entry && it.answer != null }
    }

    /** Only full waits are charged to the budget, and only for what they lasted. */
    fun waited(wait: Wait, elapsed: Duration, silent: Boolean) = lock.guarded {
        if (!wait.degraded) budget -= elapsed
        if (silent) silences++
        if (isDegraded) hasDegraded = true
    }

    /** Before the write, so an answer that lands during it is not missed. */
    fun arm(entry: Entry): InFlight = lock.guarded {
        InFlight(entry.recordType, entry.requestId).also { inFlight = it }
    }

    fun disarm() = lock.guarded { inFlight = null }

    fun countSend(entry: Entry) = lock.guarded { entry.sends++ }

    fun note(entry: Entry, answer: AssignmentResult) = lock.guarded { entry.answer = answer }

    /** The session keeps the subscription, but nothing that arrives from now on is about the batch. */
    fun close() = lock.guarded { closed = true }

    fun <T> read(block: (List<Entry>) -> T): T = lock.guarded { block(entries) }

    fun onNotification(raw: ByteArray) {
        val result = runCatchingCancellable { AssignmentResultParser.parse(raw) }.getOrNull()
        val current = lock.guarded { inFlight }
        when {
            // First, because the echo of a five-byte record reads as an answer.
            read { all -> all.any { it.sends > 0 && it.payload.contentEquals(raw) } } ->
                Log.d("Ignored the echo of an assignment record")

            result != null -> {
                lock.guarded { silences = 0 }
                if (current != null && result.recordType == current.recordType && result.requestId == current.requestId) {
                    val _ = current.signals.trySend(Signal.Answer(result))
                } else if (!correctEarlier(result)) {
                    Log.d("Ignored an assignment answer nobody waits for: requestId=%d", result.requestId)
                }
            }

            current != null && raw.names(current) -> {
                val _ = current.signals.trySend(Signal.Malformed)
            }

            // The BTU answers END_ASSIGNMENT (0x03) with an event, not an AssignmentResult, so
            // one of these per batch is expected.
            else -> Log.w(
                "Unparseable AssignmentControl notification: %s",
                raw.joinToString(" ") { it.toHexString().uppercase() }
            )
        }
    }

    /** An answer that comes too late for its own record still says how that record ended. */
    private fun correctEarlier(result: AssignmentResult): Boolean = lock.guarded {
        val entry = entries.firstOrNull { it.sends > 0 && !it.isSettled && it.isAnsweredBy(result) }
        if (closed || entry == null) return false
        entry.answer = result
        true
    }

    private fun ByteArray.names(record: InFlight): Boolean = size >= 3 &&
        this[0].toInt() == record.recordType &&
        ((this[1].toInt() and 0xFF) shl 8 or (this[2].toInt() and 0xFF)) == record.requestId

    private companion object {
        val CONFIRMED_WAIT_BUDGET = 12.seconds
        val DEGRADED_TIMEOUT = 300.milliseconds
        const val SILENT_ATTEMPTS = 3
    }
}

/**
 * Default implementation: subscribes to AssignmentControl before writing anything, correlates each
 * record with the AssignmentResult carrying its type and requestId, and closes the batch with the
 * END_ASSIGNMENT sentinel as a write of its own.
 *
 * A record that gets no answer, one that cannot be read or a "not confirmed" is sent again, with the
 * same bytes and up to [attempts] times, while the [Batch] has patience for it. A refusal is not, and
 * neither is a write that failed. A batch whose essential records were refused never sends the sentinel:
 * it fails with [AssignmentRejectedException].
 *
 * Sole owner of the AssignmentControl write path for the duration of one [executeAssignment] call.
 * The subscription outlives the call: it is launched in the session scope and ends with it, because
 * ending it earlier writes the CCCD back to 00 00 right around the REQUEST_SAB_MODE that follows.
 * Only a batch that fails cancels it here.
 *
 * @param resultTimeout wait for the AssignmentResult after each send.
 * @param subscriptionTimeout one-shot wait for the AssignmentControl CCCD to arm before the
 *   batch starts. The Android default tolerates a blind run. The pilot uses [strict].
 */
class DefaultAssignmentManager private constructor(
    private val resultTimeout: Duration,
    private val subscriptionTimeout: Duration,
    private val requireConfirmation: Boolean,
    private val attempts: Int,
    private val timeSource: TimeSource
) : AssignmentManager {
    // Keep the original public JVM no-arg constructor for Java and reflective callers.
    constructor() : this(RESULT_TIMEOUT, SUBSCRIPTION_TIMEOUT)

    constructor(
        resultTimeout: Duration = RESULT_TIMEOUT,
        subscriptionTimeout: Duration = SUBSCRIPTION_TIMEOUT
    ) : this(resultTimeout, subscriptionTimeout, TimeSource.Monotonic)

    /** For the tests, whose time is virtual. */
    internal constructor(resultTimeout: Duration, subscriptionTimeout: Duration, timeSource: TimeSource) :
        this(resultTimeout, subscriptionTimeout, requireConfirmation = false, attempts = MAX_SENDS, timeSource)

    companion object {
        private val RESULT_TIMEOUT = 2.seconds
        private val SUBSCRIPTION_TIMEOUT = 2.seconds
        private const val MAX_SENDS = 3

        /** Opt in to confirmed assignment only. Never send END after an unconfirmed record. */
        fun strict() = DefaultAssignmentManager(
            resultTimeout = 300.milliseconds,
            subscriptionTimeout = 2.seconds,
            requireConfirmation = true,
            attempts = 1,
            timeSource = TimeSource.Monotonic
        )
    }

    override suspend fun executeAssignment(
        transport: GattTransport,
        scope: CoroutineScope,
        colorRegistrationNeeded: Boolean
    ): Result<AssignmentReport> = runCatchingCancellable {
        val sequence = AssignmentBuilder.buildStandardAssignmentSequence(colorRegistrationNeeded)
        // Avoid a partial batch if the host already knows a record will not fit.
        transport.writeLimits?.let { limits ->
            require(sequence.all { limits.permits(it.encode().size, response = false) } &&
                limits.permits(AssignmentRecord.EndAssignment.encode().size, response = false)) {
                "Assignment exceeds the host write limit"
            }
        }
        Log.i("Starting dynamic assignment sequence (${sequence.size} records)")

        // A fresh one per call: request ids restart at 1 on every session.
        val batch = Batch(sequence, resultTimeout, bounded = !requireConfirmation)
        val subscriptionJob = try {
            subscribeToResults(transport, scope, batch)
        } catch (e: Throwable) {
            if (e.isCancellationOfTheCaller()) throw e
            if (requireConfirmation) throw IllegalStateException("Assignment notifications unavailable", e)
            Log.w(e, "AssignmentControl subscription did not arm; running the assignment blind (results will all read as timed out)")
            null
        }

        try {
            batch.read { it }.forEachIndexed { index, entry ->
                if (requireConfirmation) {
                    check(subscriptionJob?.isActive == true) { "Assignment notifications stopped" }
                }
                Log.d("Writing assignment record #%d (type %d) [%d bytes]", index, entry.recordType, entry.payload.size)
                settle(transport, batch, entry, listening = subscriptionJob != null)
                if (requireConfirmation) {
                    check(batch.read { entry.isAccepted }) { "Unconfirmed assignment record #$index" }
                }
            }

            if (requireConfirmation) {
                check(subscriptionJob?.isActive == true && batch.read { all -> all.all { it.isAccepted } }) {
                    "Incomplete assignment"
                }
            } else {
                // Here and not per record, because a refusal can arrive after its own record.
                failIfEssentialRefused(batch)
                for (entry in batch.read { it }) {
                    if (batch.deservesLastSend(entry, attempts)) {
                        settle(transport, batch, entry, listening = subscriptionJob != null, isLastSend = true)
                    }
                }
                failIfEssentialRefused(batch)
            }
            // END_ASSIGNMENT is a control write of its own, sent after the batch and never
            // correlated: the BTU answers it with an event, not with an AssignmentResult.
            write(transport, AssignmentRecord.EndAssignment.encode())
        } catch (e: Throwable) {
            subscriptionJob?.cancel()
            throw e
        } finally {
            batch.close()
        }

        batch.read(::reportOf).copy(degraded = batch.everDegraded).also(::log)
    }

    private fun failIfEssentialRefused(batch: Batch) {
        val refused = batch.read { all ->
            all.filter { it.essential != null }.mapNotNull { it.answer }.filter { it.isRefusal }
        }
        if (refused.isNotEmpty()) throw AssignmentRejectedException(refused)
    }

    /** Sends one record until the BTU settles it or there is no point in sending it again. */
    private suspend fun settle(
        transport: GattTransport,
        batch: Batch,
        entry: Entry,
        listening: Boolean,
        isLastSend: Boolean = false
    ) {
        val current = batch.arm(entry)
        try {
            do {
                // Before the write: its echo can come back while it is still going out.
                batch.countSend(entry)
                write(transport, entry.payload)
                if (!listening) return
                val wait = if (isLastSend) batch.lastWait() else batch.nextWait()
                val started = timeSource.markNow()
                val outOfSends = isLastSend || entry.sends >= attempts
                val signal = current.awaitSignal(wait.limit, skipMalformed = outOfSends || wait.degraded)
                val told = (signal as? Signal.Answer)?.result
                val answer = if (told?.isFinal == true) told else current.takeLeftover() ?: told
                if (answer != null) batch.note(entry, answer)
                batch.waited(wait, started.elapsedNow(), silent = signal == null && answer == null)
                val lastSend = outOfSends || (wait.degraded && batch.isDegraded)
            } while (batch.read { entry.isWorthAskingAgain } && !lastSend)
        } finally {
            batch.disarm()
        }
        logUnaccepted(entry.requestId, batch.read { entry.answer })
    }

    /** Null is silence. With no send left, one that cannot be read does not end the wait. */
    private suspend fun InFlight.awaitSignal(limit: Duration, skipMalformed: Boolean): Signal? =
        withTimeoutOrNull(limit) {
            var signal = signals.receive()
            while (skipMalformed && signal is Signal.Malformed) signal = signals.receive()
            signal
        }

    private suspend fun write(transport: GattTransport, payload: ByteArray) {
        val _ = transport.writeCharacteristic(
            serviceUuid = SabGattUuids.SERVICE_ASSIGNMENT,
            characteristicUuid = SabGattUuids.CHAR_ASSIGNMENT_CONTROL,
            payload = payload,
            withResponse = false
        ).getOrThrow()
    }

    private fun reportOf(entries: List<Entry>) = AssignmentReport(
        written = entries.size,
        accepted = entries.count { it.isAccepted },
        rejected = entries.mapNotNull { entry -> entry.answer?.takeIf { !it.status.isAccepted } },
        timedOut = entries.filter { it.answer == null }.map { it.requestId },
        unconfirmedEssentials = entries.filterNot { it.isSettled }.mapNotNull { it.essential },
        resent = entries.sumOf { it.sends - 1 }
    )

    private fun logUnaccepted(requestId: Int, answer: AssignmentResult?) {
        when {
            answer == null -> Log.w("BTU did not answer assignment record requestId=%d", requestId)
            !answer.status.isAccepted -> Log.w(
                "BTU did not accept assignment record: requestId=%d, status=%s (0x%02X), errorPosition=%s",
                requestId,
                answer.status.name,
                answer.rawStatus,
                answer.errorPosition?.toString() ?: "none"
            )
        }
    }

    private fun log(report: AssignmentReport) {
        if (report.isClean) {
            Log.i("Dynamic assignment completed: %d/%d records accepted by the BTU", report.accepted, report.written)
        } else {
            Log.w(
                "Dynamic assignment INCOMPLETE: %d accepted, %d rejected, %d unanswered out of %d written",
                report.accepted,
                report.rejected.size,
                report.timedOut.size,
                report.written
            )
        }
    }

    private suspend fun subscribeToResults(transport: GattTransport, scope: CoroutineScope, batch: Batch): Job {
        val armed = CompletableDeferred<Unit>()
        val job = scope.launch {
            try {
                transport.observeNotifications(
                    serviceUuid = SabGattUuids.SERVICE_ASSIGNMENT,
                    characteristicUuid = SabGattUuids.CHAR_ASSIGNMENT_CONTROL,
                    onSubscriptionArmed = { armed.complete(Unit) }
                ).collect(batch::onNotification)
            } catch (e: Throwable) {
                if (e.isCancellationOfTheCaller()) {
                    Log.d("AssignmentControl notifications subscription cancelled")
                    throw e
                }
                Log.w(e, "AssignmentControl notifications subscription terminated with error")
                if (!armed.isCompleted) armed.completeExceptionally(e)
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && !armed.isCompleted) armed.completeExceptionally(cause)
        }
        try {
            withTimeout(subscriptionTimeout) { armed.await() }
        } catch (e: Throwable) {
            job.cancel()
            throw e
        }
        return job
    }
}
