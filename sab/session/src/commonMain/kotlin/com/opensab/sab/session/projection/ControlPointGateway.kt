package com.opensab.sab.session.projection

import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.ReceiptParser
import com.opensab.sab.session.SessionLock
import com.opensab.sab.session.ble.GattIds
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class ControlPointLease internal constructor(val token: Long, val ownerId: String)

class ControlPointExclusiveHoldException(ownerId: String) :
    IllegalStateException("ControlPoint reserved by $ownerId")

data class RawControlPointResponse(
    val matched: Boolean,
    val rxRaw: ByteArray?,
    val statusCode: Int?,
    val errorPosition: Int?,
    val rttMs: Long,
    val timedOut: Boolean,
    val unexpectedRx: List<ByteArray> = emptyList()
) {
    override fun equals(other: Any?): Boolean =
        other is RawControlPointResponse && matched == other.matched && rxRaw.contentEquals(other.rxRaw) &&
            statusCode == other.statusCode && errorPosition == other.errorPosition && rttMs == other.rttMs &&
            timedOut == other.timedOut && unexpectedRx.size == other.unexpectedRx.size &&
            unexpectedRx.indices.all { unexpectedRx[it].contentEquals(other.unexpectedRx[it]) }

    override fun hashCode(): Int {
        var hash = 31 * matched.hashCode() + rxRaw.contentHashCode()
        hash = 31 * hash + statusCode.hashCode()
        hash = 31 * hash + errorPosition.hashCode()
        hash = 31 * hash + rttMs.hashCode()
        hash = 31 * hash + timedOut.hashCode()
        return unexpectedRx.fold(hash) { acc, bytes -> 31 * acc + bytes.contentHashCode() }
    }
}

/**
 * Single owner of the Data Communication ControlPoint write path.
 *
 * One writer (FIFO queue + Mutex), because the BTU takes one command in flight at a time; one
 * subscription to ControlPoint notifications for the whole session; and each write waits for the
 * Receipt matching its commandId and requestId, with a 2000 ms watchdog. A [ReceiptRetryPolicy] says
 * which commands are written again when it expires.
 */
interface ControlPointGateway {
    suspend fun start(transport: GattTransport, scope: CoroutineScope)
    fun stop()

    suspend fun dispatch(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray
    ): Receipt

    /**
     * Writes the frame once, whatever the policy says of its command, and waits [timeout] for its Receipt.
     *
     * With [preempt] it does not wait for its turn either: all that was handed over before ends with
     * [ProjectionSupersededException], even in the window of its first write. Only for a session that is
     * ending. A frame that is not admitted ends nothing.
     */
    suspend fun dispatchOnce(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray,
        timeout: Duration,
        preempt: Boolean = false
    ): Receipt = dispatch(transport, commandId, requestId, payload)

    /**
     * Says that every [commandId] frame already handed over is out of date. One in flight keeps the window
     * of its first write and is not written again; one still queued is never written. Those that had more
     * than one write end with [ProjectionSupersededException]. Frames handed over later are not affected.
     */
    fun supersede(commandId: CommandId) = Unit

    suspend fun acquireExclusive(ownerId: String): ControlPointLease
    fun releaseExclusive(lease: ControlPointLease): Boolean
    suspend fun dispatchRaw(
        lease: ControlPointLease,
        rawCommandId: Int,
        requestId: Int,
        payload: ByteArray,
        timeoutMs: Long = 2000L
    ): RawControlPointResponse

    fun clear()
}

class DefaultControlPointGateway(
    private val retries: ReceiptRetryPolicy = ReceiptRetryPolicy.NONE
) : ControlPointGateway {

    /**
     * One command, whatever the times it is written. What the BTU says of it is kept here and not in the
     * wake-up, so an answer that arrives between two waits is still there when the next one looks.
     */
    private class Pending(
        val commandId: CommandId,
        val requestId: Int,
        val frame: ByteArray,
        val attempts: Int,
        val window: Duration
    ) {
        @Volatile var receipt: Receipt? = null
            private set

        /** Something came that names this command, and nothing else in it can be read. */
        @Volatile var isAnswerDamaged = false

        /** Told from outside that it is out of date. Set and read under [pendingLock]. */
        var isMarked = false

        /** Something that cannot wait has taken over: it ends even in the window of its first write. */
        @Volatile var isPreempted = false
        val wakeUp = Channel<Unit>(Channel.CONFLATED)

        fun accept(raw: ByteArray) {
            val parsed = runCatchingCancellable { ReceiptParser.parse(raw) }.getOrNull()
            when {
                // First, because the echo of an indicators frame reads as an accepted Receipt. No command
                // is three bytes long, and at that length an echo and a plain Receipt are the same.
                raw.size != RECEIPT_SIZE && raw.contentEquals(frame) -> Log.d("Ignored the echo of commandId=0x%02X", commandId.value)

                parsed != null && parsed.commandId == commandId && parsed.requestId == requestId -> {
                    if (receipt == null) receipt = parsed
                    val _ = wakeUp.trySend(Unit)
                }

                parsed == null && raw.size >= 2 &&
                    raw[0] == commandId.value.toByte() && raw[1] == requestId.toByte() -> {
                    isAnswerDamaged = true
                    val _ = wakeUp.trySend(Unit)
                }

                else -> Log.d("Ignored a ControlPoint notification of another command")
            }
        }
    }

    private val pendingLock = SessionLock()

    /** In order of arrival, each one until it ends and not only while it waits for its turn. */
    private val pendingCommands = ArrayDeque<Pending>()
    private val commandMutex = Mutex()
    private class RawWaiter(val command: Int, val id: Int) {
        val result = CompletableDeferred<ByteArray>()
        private val unexpected = mutableListOf<ByteArray>()

        private val responseLock = SessionLock()

        fun accept(raw: ByteArray) {
            responseLock.guarded {
                if (result.isCompleted) return
                if (raw.size in 3..4 && raw[0] == command.toByte() && raw[1] == id.toByte()) {
                    result.complete(raw.copyOf())
                } else if (unexpected.size < 16) {
                    unexpected.add(raw.copyOf())
                }
            }
        }

        fun unexpectedRx() = responseLock.guarded { unexpected.toList() }
    }

    /** The gateway owns one subscription and its waiters. Old collectors cannot signal a new link. */
    private class Link(val transport: GattTransport) {
        @Volatile var waiter: Pending? = null
        @Volatile var rawWaiter: RawWaiter? = null

        fun cancelWaiters() {
            waiter?.wakeUp?.cancel()
            rawWaiter?.result?.cancel()
        }
    }

    @Volatile private var subscriptionJob: Job? = null
    private var link: Link? = null
    private var nextToken = 0L
    private var acquiring: ControlPointLease? = null
    private var exclusiveLease: ControlPointLease? = null

    private fun checkAdmission() {
        (exclusiveLease ?: acquiring)?.let { throw ControlPointExclusiveHoldException(it.ownerId) }
    }

    override fun supersede(commandId: CommandId) = pendingLock.guarded { mark { it.commandId == commandId } }

    /** Only what is already here, so it cannot reach a later command. Call it under [pendingLock]. */
    private fun mark(which: (Pending) -> Boolean) = pendingCommands.filter(which).forEach {
        it.isMarked = true
        val _ = it.wakeUp.trySend(Unit)
    }

    private fun newerThan(pending: Pending): Pending? =
        pendingCommands.asSequence().dropWhile { it !== pending }.drop(1).firstOrNull { it.commandId == pending.commandId }

    private fun isSuperseded(pending: Pending): Boolean =
        pendingLock.guarded { pending.isMarked || newerThan(pending) != null }

    private fun supersededException(pending: Pending) = ProjectionSupersededException(
        "Command 0x${pending.commandId.value.toString(16).padStart(2, '0')} (requestId=${pending.requestId}) is out of date"
    )

    override suspend fun acquireExclusive(ownerId: String): ControlPointLease {
        val lease = pendingLock.guarded {
            checkAdmission()
            check(link != null) { "ControlPoint subscription is inactive" }
            ControlPointLease(++nextToken, ownerId).also {
                acquiring = it
                mark { true }
            }
        }
        try {
            return commandMutex.withLock {
                pendingLock.guarded {
                    if (acquiring !== lease) throw CancellationException("ControlPoint stopped")
                    exclusiveLease = lease
                    acquiring = null
                    lease
                }
            }
        } finally {
            pendingLock.guarded { if (acquiring === lease) acquiring = null }
        }
    }

    override fun releaseExclusive(lease: ControlPointLease): Boolean = pendingLock.guarded {
        if (exclusiveLease !== lease) return false
        exclusiveLease = null
        true
    }

    override suspend fun dispatchRaw(
        lease: ControlPointLease,
        rawCommandId: Int,
        requestId: Int,
        payload: ByteArray,
        timeoutMs: Long
    ): RawControlPointResponse {
        val frame = payload.copyOf()
        require(frame.size >= 2)
        require(rawCommandId in 0..0xFF)
        require(rawCommandId != CommandId.FIRMWARE_UPDATE.value) { "DFU command 0x0B is unconditionally blocked" }
        require((frame[0].toInt() and 0xFF) == rawCommandId)
        require((frame[1].toInt() and 0xFF) == (requestId and 0xFF))
        pendingLock.guarded { check(exclusiveLease === lease) }
        return commandMutex.withLock {
            val target = RawWaiter(rawCommandId, requestId)
            val current = pendingLock.guarded {
                check(exclusiveLease === lease)
                checkNotNull(link).also { it.rawWaiter = target }
            }
            try {
                val started = TimeSource.Monotonic.markNow()
                writeFrame(current.transport, frame)
                val rx = withTimeoutOrNull(timeoutMs) { target.result.await() }
                RawControlPointResponse(
                    matched = rx != null,
                    rxRaw = rx,
                    statusCode = rx?.get(2)?.toInt()?.and(0xFF),
                    errorPosition = rx?.getOrNull(3)?.toInt()?.and(0xFF),
                    rttMs = started.elapsedNow().inWholeMilliseconds,
                    timedOut = rx == null,
                    unexpectedRx = target.unexpectedRx()
                )
            } finally {
                current.rawWaiter = null
            }
        }
    }

    private suspend fun writeFrame(transport: GattTransport, frame: ByteArray) {
        currentCoroutineContext().ensureActive()
        transport.writeLimits?.let { require(it.permits(frame.size, response = false)) }
        val _ = transport.writeCharacteristic(
            serviceUuid = GattIds.SERVICE_DATA_COMM,
            characteristicUuid = GattIds.CHAR_DATA_COMM_CONTROL_POINT,
            payload = frame,
            withResponse = false
        ).getOrThrow()
    }

    override suspend fun start(transport: GattTransport, scope: CoroutineScope) {
        if (subscriptionJob?.isActive == true) return
        stop()

        val current = Link(transport)
        val armed = CompletableDeferred<Unit>()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            try {
                transport.observeNotifications(
                    serviceUuid = GattIds.SERVICE_DATA_COMM,
                    characteristicUuid = GattIds.CHAR_DATA_COMM_CONTROL_POINT,
                    onSubscriptionArmed = {
                        pendingLock.guarded {
                            if (subscriptionJob !== owner) throw CancellationException("ControlPoint stopped")
                            link = current
                        }
                        armed.complete(Unit)
                    }
                ).collect { raw ->
                    current.rawWaiter?.let {
                        it.accept(raw)
                        return@collect
                    }
                    current.waiter?.accept(raw)
                }
            } catch (e: Throwable) {
                if (e.isCancellationOfTheCaller()) {
                    Log.d("ControlPoint notifications subscription cancelled")
                    throw e
                }
                Log.w(e, "ControlPoint notifications subscription terminated with error")
                if (!armed.isCompleted) {
                    armed.completeExceptionally(e)
                }
            }
        }
        job.invokeOnCompletion { cause ->
            closeLink(current)
            if (!armed.isCompleted) {
                armed.completeExceptionally(cause ?: IllegalStateException("ControlPoint notifications ended"))
            }
        }
        subscriptionJob = job
        job.start()
        try {
            withTimeout(2.seconds) { armed.await() }
        } catch (e: Throwable) {
            job.cancel()
            closeLink(current)
            if (subscriptionJob === job) subscriptionJob = null
            throw e
        }
    }

    private fun closeLink(current: Link) {
        pendingLock.guarded {
            if (link === current) {
                link = null
                acquiring = null
                exclusiveLease = null
            }
        }
        current.cancelWaiters()
    }

    override fun stop() {
        subscriptionJob?.cancel()
        subscriptionJob = null
        pendingLock.guarded { link }?.let(::closeLink)
        clear()
    }

    override suspend fun dispatch(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray
    ): Receipt = submit(
        transport,
        Pending(commandId, requestId, payload.copyOf(), retries.attemptsFor(commandId), RECEIPT_WINDOW)
    )

    override suspend fun dispatchOnce(
        transport: GattTransport,
        commandId: CommandId,
        requestId: Int,
        payload: ByteArray,
        timeout: Duration,
        preempt: Boolean
    ): Receipt = submit(transport, Pending(commandId, requestId, payload.copyOf(), attempts = 1, timeout), preempt)

    private suspend fun submit(transport: GattTransport, pending: Pending, preempt: Boolean = false): Receipt {
        val current = pendingLock.guarded {
            checkAdmission()
            val active = checkNotNull(link) { "ControlPointGateway must be started before dispatching frames" }
            if (active.transport !== transport) throw CancellationException("ControlPoint link changed")
            // A resend of the same command gives way to this one.
            pendingCommands.filter { it.commandId == pending.commandId }.forEach { val _ = it.wakeUp.trySend(Unit) }
            // Once it is known to be admitted, and before it is one of them itself.
            if (preempt) {
                pendingCommands.forEach { it.isPreempted = true }
                mark { true }
            }
            pendingCommands.addLast(pending)
            active
        }
        Log.d(
            "Enqueued commandId=0x%02X requestId=%d bytes=%d",
            pending.commandId.value, pending.requestId, pending.frame.size
        )
        return try {
            awaitTurn(pending)
            try {
                sendFrameAndWaitForReceipt(current, pending)
            } finally {
                commandMutex.unlock()
            }
        } finally {
            pendingLock.guarded { pendingCommands.remove(pending) }
        }
    }

    private suspend fun awaitTurn(pending: Pending) {
        try {
            commandMutex.lock()
        } catch (cancelled: CancellationException) {
            val commandId = pending.commandId
            val requestId = pending.requestId
            val replacement = pendingLock.guarded { newerThan(pending) }
            if (replacement != null) {
                Log.d(
                    "Superseded in queue commandId=0x%02X requestId=%d cancelled with newer requestId=%d waiting",
                    commandId.value, requestId, replacement.requestId
                )
            } else {
                Log.d("Cancelled in queue commandId=0x%02X requestId=%d", commandId.value, requestId)
            }
            throw cancelled
        }
    }

    override fun clear() {
        pendingLock.guarded { pendingCommands.clear() }
    }

    /**
     * Writes the frame up to as many times as it has attempts, always with the same bytes: a Receipt
     * does not say which send it answers, so a late one is as good. [pending] is armed for all of them,
     * or what arrives during a second write would be lost.
     *
     * The first write always keeps its whole window, because nothing else may go out until the BTU has
     * answered or had its time, unless it is preempted. From the second on, a frame that is out of date ends
     * at once.
     */
    private suspend fun awaitReceipt(current: Link, pending: Pending): Receipt {
        pendingLock.guarded {
            if (link !== current) throw CancellationException("ControlPoint stopped")
            // Before the mark, so that what the lab finds queued is told about the lab.
            checkAdmission()
            if (pending.isMarked) throw supersededException(pending)
            current.waiter = pending
        }
        try {
            val attempts = pending.attempts
            for (attempt in 1..attempts) {
                pending.isAnswerDamaged = false
                Log.d(
                    "Writing to wire commandId=0x%02X requestId=%d bytes=%d attempt=%d of %d",
                    pending.commandId.value, pending.requestId, pending.frame.size, attempt, attempts
                )
                writeFrame(current.transport, pending.frame)
                val canResend = attempt < attempts
                val _ = withTimeoutOrNull(pending.window) {
                    while (
                        pending.receipt == null &&
                        !(canResend && pending.isAnswerDamaged) &&
                        !(attempt > 1 && isSuperseded(pending)) &&
                        !pending.isPreempted
                    ) {
                        pending.wakeUp.receive()
                    }
                }
                pending.receipt?.let { return it }
                if (pending.isPreempted || (attempts > 1 && isSuperseded(pending))) throw supersededException(pending)
                pendingLock.guarded { if (link !== current) throw CancellationException("ControlPoint stopped") }
            }
        } finally {
            current.waiter = null
        }
        throw ProjectionTimeoutException(
            "Watchdog expired waiting for Receipt on command 0x${pending.commandId.value.toString(16).uppercase().padStart(2, '0')} (requestId=${pending.requestId})"
        )
    }

    private suspend fun sendFrameAndWaitForReceipt(current: Link, pending: Pending): Receipt {
        val receipt = awaitReceipt(current, pending)
        if (pending.commandId == CommandId.REQUEST_SAB_MODE) {
            Log.i(
                "BTU answered SAB_MODE request: requestId=%d, status=0x%02X",
                receipt.requestId,
                receipt.rawStatus
            )
        }

        if (!receipt.isSuccess) {
            Log.w(
                "BTU rejected projection frame: commandId=0x%02X, requestId=%d, status=0x%02X, errorPosition=%s",
                receipt.commandId.value,
                receipt.requestId,
                receipt.rawStatus,
                receipt.errorPosition?.toString() ?: "none"
            )
            throw ProjectionRejectedException(
                status = receipt.rawStatus,
                errorPosition = receipt.errorPosition
            )
        }

        Log.i(
            "BTU acknowledged frame successfully: commandId=0x%02X, requestId=%d",
            receipt.commandId.value,
            receipt.requestId
        )
        return receipt
    }

    private companion object {
        val RECEIPT_WINDOW = 2.seconds
        const val RECEIPT_SIZE = 3
    }
}
