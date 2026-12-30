package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What the gateway does when the Receipt of a frame does not come, or comes damaged. */
@OptIn(ExperimentalCoroutinesApi::class)
class ControlPointRetryTest {

    private class Reply(val after: Duration, val bytes: ByteArray)

    private class Write(val at: Long, val payload: ByteArray) {
        val command = payload[0].toInt()
        val id = payload[1].toInt()
    }

    /** Answers each write as [script] says for its frame and attempt; null means accepted at once. */
    private class Cluster(
        private val scope: TestScope,
        private val failure: Throwable? = null,
        private val writeTakes: (attempt: Int) -> Duration = { Duration.ZERO },
        private val script: (frame: Write, attempt: Int) -> List<Reply>? = { _, _ -> null }
    ) : GattTransport {
        val writes = mutableListOf<Write>()
        private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

        fun of(command: CommandId) = writes.filter { it.command == command.value }

        fun say(vararg bytes: Int) {
            val _ = inbox.trySend(ByteArray(bytes.size) { bytes[it].toByte() })
        }

        override val negotiatedMtu = 247
        override val connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected(negotiatedMtu))
        override suspend fun requestMtu(mtu: Int) = Result.success(mtu)
        override suspend fun disconnect() = Unit
        override suspend fun readCharacteristic(serviceUuid: GattId, characteristicUuid: GattId): Result<ByteArray> =
            Result.failure(IllegalStateException("Nothing to read here"))

        override suspend fun writeCharacteristic(
            serviceUuid: GattId, characteristicUuid: GattId, payload: ByteArray, withResponse: Boolean
        ): Result<ByteArray> {
            val write = Write(scope.currentTime, payload.copyOf()).also { writes += it }
            failure?.let { return Result.failure(it) }
            val attempt = writes.count { it.command == write.command && it.id == write.id }
            for (reply in script(write, attempt) ?: listOf(receipt(write))) {
                scope.backgroundScope.launch {
                    delay(reply.after)
                    inbox.send(reply.bytes)
                }
            }
            delay(writeTakes(attempt))
            return Result.success(payload)
        }

        override fun observeNotifications(
            serviceUuid: GattId, characteristicUuid: GattId, onSubscriptionArmed: (suspend () -> Unit)?
        ): Flow<ByteArray> = flow {
            onSubscriptionArmed?.invoke()
            for (value in inbox) emit(value)
        }
    }

    private suspend fun TestScope.gateway(
        cluster: Cluster,
        retries: ReceiptRetryPolicy = ReceiptRetryPolicy.RESEND_SCREENS
    ) = DefaultControlPointGateway(retries).also { it.start(cluster, backgroundScope) }

    private suspend fun ControlPointGateway.send(cluster: Cluster, frame: ByteArray) =
        dispatch(cluster, checkNotNull(CommandId.fromValue(frame[0].toInt())), frame[1].toInt(), frame)

    @Test
    fun aLostReceiptIsAskedForAgainWithTheSameBytes() = runTest {
        val cluster = Cluster(this) { _, attempt -> if (attempt == 1) SILENCE else null }

        val receipt = gateway(cluster).send(cluster, page(7))

        assertTrue(receipt.isSuccess)
        val (first, second) = cluster.writes.also { assertEquals(2, it.size) }
        assertContentEquals(first.payload, second.payload)
        assertEquals(2_000, second.at - first.at)
    }

    @Test
    fun threeSilencesAreATimeout() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }

        assertFailsWith<ProjectionTimeoutException> { gateway(cluster).send(cluster, popUp(7)) }

        assertEquals(listOf(0L, 2_000L, 4_000L), cluster.writes.map { it.at })
        assertEquals(6_000, currentTime)
    }

    @Test
    fun aReceiptOfTheFirstSendServesTheSecond() = runTest {
        val cluster = Cluster(this) { write, attempt ->
            when {
                write.id != 7 -> SILENCE
                attempt == 1 -> listOf(receipt(write, after = 2_100.milliseconds))
                else -> listOf(receipt(write, after = 200.milliseconds))
            }
        }
        val gateway = gateway(cluster)

        assertTrue(gateway.send(cluster, page(7)).isSuccess)
        assertEquals(2_100, currentTime)
        assertEquals(2, cluster.writes.size)

        // The second answer lands while the next page waits for its own.
        assertFailsWith<ProjectionTimeoutException> { gateway.send(cluster, page(8)) }
        assertEquals(3, cluster.writes.count { it.id == 8 })
    }

    @Test
    fun aReceiptThatArrivesWhileRewritingIsNotLost() = runTest {
        val cluster = Cluster(
            this,
            writeTakes = { attempt -> if (attempt == 2) 500.milliseconds else Duration.ZERO }
        ) { write, attempt -> if (attempt == 1) listOf(receipt(write, after = 2_100.milliseconds)) else SILENCE }

        assertTrue(gateway(cluster).send(cluster, page(7)).isSuccess)

        assertEquals(2, cluster.writes.size)
        assertEquals(2_500, currentTime)
    }

    @Test
    fun aRejectionIsWrittenOnce() = runTest {
        for (status in listOf(0x0B, 0x0C, 0x42)) {
            val cluster = Cluster(this) { write, _ -> listOf(receipt(write, status)) }

            val rejection = assertFailsWith<ProjectionRejectedException> { gateway(cluster).send(cluster, page(7)) }

            assertEquals(status, rejection.status)
            assertEquals(1, cluster.writes.size)
        }
    }

    @Test
    fun aMalformedReceiptOfMineIsResentAtOnce() = runTest {
        val cluster = Cluster(this) { write, attempt ->
            if (attempt == 1) listOf(Reply(100.milliseconds, byteArrayOf(1, write.payload[1]))) else null
        }

        assertTrue(gateway(cluster).send(cluster, page(7)).isSuccess)

        assertEquals(listOf(0L, 100L), cluster.writes.map { it.at })
    }

    @Test
    fun aMalformedReceiptOfAnotherFrameIsIgnored() = runTest {
        val cluster = Cluster(this) { write, _ ->
            listOf(Reply(100.milliseconds, byteArrayOf(1, 99)), receipt(write, after = 500.milliseconds))
        }

        assertTrue(gateway(cluster).send(cluster, page(7)).isSuccess)

        assertEquals(1, cluster.writes.size)
    }

    /** With nothing left to send, a damaged Receipt does not end the wait for a good one. */
    @Test
    fun aMalformedReceiptOfTheLastSendKeepsWaiting() = runTest {
        val cluster = Cluster(this) { write, attempt ->
            val damaged = Reply(Duration.ZERO, byteArrayOf(1, write.payload[1]))
            if (attempt < 3) listOf(damaged) else listOf(damaged, receipt(write, after = 700.milliseconds))
        }

        assertTrue(gateway(cluster).send(cluster, page(7)).isSuccess)

        assertEquals(3, cluster.writes.size)
        assertEquals(700, currentTime)
    }

    /** `[03, id, 00, mask]` reads as an accepted Receipt, and a dismissal has the length of a damaged one. */
    @Test
    fun theEchoOfAFrameIsNotItsReceipt() = runTest {
        val cluster = Cluster(this) { write, _ ->
            val echo = Reply(Duration.ZERO, write.payload)
            if (write.command == 3) listOf(echo) else listOf(echo, receipt(write, after = 1_500.milliseconds))
        }
        val gateway = gateway(cluster)

        assertFailsWith<ProjectionTimeoutException> { gateway.send(cluster, byteArrayOf(3, 7, 0, 1)) }
        assertTrue(gateway.send(cluster, byteArrayOf(2, 8, 0, 0, 0)).isSuccess)

        assertEquals(1, cluster.of(CommandId.POP_UP).size)
    }

    @Test
    fun indicatorsAndSabRequestsAreWrittenOnce() = runTest {
        for (frame in listOf(indicators(7), byteArrayOf(0x0A, 7))) {
            val cluster = Cluster(this) { _, _ -> SILENCE }
            val started = currentTime

            assertFailsWith<ProjectionTimeoutException> { gateway(cluster).send(cluster, frame) }

            assertEquals(1, cluster.writes.size)
            assertEquals(2_000, currentTime - started)
        }
    }

    @Test
    fun aWriteFailureIsNotRetried() = runTest {
        val cause = IllegalStateException("GATT refused the write")
        val cluster = Cluster(this, failure = cause)

        assertSame(cause, assertFailsWith<IllegalStateException> { gateway(cluster).send(cluster, page(7)) })
        assertEquals(1, cluster.writes.size)
    }

    @Test
    fun theDefaultPolicyWritesEverythingOnce() = runTest {
        for (frame in listOf(page(7), popUp(7))) {
            val cluster = Cluster(this) { write, _ -> listOf(Reply(Duration.ZERO, write.payload.copyOf(2))) }
            val started = currentTime
            val gateway = DefaultControlPointGateway().also { it.start(cluster, backgroundScope) }

            assertFailsWith<ProjectionTimeoutException> { gateway.send(cluster, frame) }

            assertEquals(1, cluster.writes.size)
            assertEquals(2_000, currentTime - started)
        }
    }

    /** A resend must not go out on a link that ended while its window was open. */
    @Test
    fun aStoppedGatewayDoesNotResend() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }
        val gateway = gateway(cluster)
        val sent = async { gateway.send(cluster, page(7)) }
        advanceTimeBy(2_500.milliseconds)

        gateway.stop()
        runCurrent()

        assertTrue(sent.isCancelled)
        assertEquals(2, cluster.writes.size)
    }

    private class Outcome(val result: Result<Receipt>, val at: Long)

    /** Sends [frame] after [at] and keeps how and when it ended, without failing the test. */
    private fun TestScope.sendAt(at: Duration, gateway: ControlPointGateway, cluster: Cluster, frame: ByteArray) = async {
        delay(at)
        val result = runCatching { gateway.send(cluster, frame) }
        Outcome(result, currentTime)
    }

    @Test
    fun aNewerPageWaitsForTheFirstWindow() = runTest {
        val cluster = Cluster(this) { write, _ -> if (write.id == 7) SILENCE else null }
        val gateway = gateway(cluster)
        val old = sendAt(Duration.ZERO, gateway, cluster, page(7))
        val new = sendAt(500.milliseconds, gateway, cluster, page(8))

        assertIs<ProjectionSupersededException>(old.await().result.exceptionOrNull())
        assertTrue(new.await().result.isSuccess)
        assertEquals(2_000, old.await().at)
        assertEquals(listOf(7 to 0L, 8 to 2_000L), cluster.writes.map { it.id to it.at })
    }

    @Test
    fun aNewerPageCutsARetryAtOnce() = runTest {
        val cluster = Cluster(this) { write, _ -> if (write.id == 7) SILENCE else null }
        val gateway = gateway(cluster)
        val old = sendAt(Duration.ZERO, gateway, cluster, page(7))
        val new = sendAt(2_500.milliseconds, gateway, cluster, page(8))

        assertIs<ProjectionSupersededException>(old.await().result.exceptionOrNull())
        assertEquals(2_500, old.await().at)
        assertTrue(new.await().result.isSuccess)
        assertEquals(listOf(7 to 0L, 7 to 2_000L, 8 to 2_500L), cluster.writes.map { it.id to it.at })
    }

    @Test
    fun supersedingFromOutsideWorksTheSame() = runTest {
        for ((markedAt, endsAt) in listOf(500 to 2_000L, 2_500 to 2_500L)) {
            val cluster = Cluster(this) { _, _ -> SILENCE }
            val gateway = gateway(cluster)
            val started = currentTime
            val old = sendAt(Duration.ZERO, gateway, cluster, page(7))
            delay(markedAt.milliseconds)
            gateway.supersede(CommandId.MYSTERY_BOX)

            assertIs<ProjectionSupersededException>(old.await().result.exceptionOrNull())
            assertEquals(endsAt, old.await().at - started)
        }
    }

    @Test
    fun aQueuedAndSupersededPageIsNeverWritten() = runTest {
        val cluster = Cluster(this) { write, _ -> if (write.command == 3) SILENCE else null }
        val gateway = gateway(cluster)
        val indicator = sendAt(Duration.ZERO, gateway, cluster, indicators(6))
        val page = sendAt(100.milliseconds, gateway, cluster, page(7))
        delay(200.milliseconds)
        gateway.supersede(CommandId.MYSTERY_BOX)

        assertIs<ProjectionTimeoutException>(indicator.await().result.exceptionOrNull())
        assertIs<ProjectionSupersededException>(page.await().result.exceptionOrNull())
        assertTrue(cluster.of(CommandId.MYSTERY_BOX).isEmpty())
    }

    @Test
    fun supersedingDoesNotReachALaterCommand() = runTest {
        val cluster = Cluster(this) { write, _ -> if (write.command == 3) SILENCE else null }
        val gateway = gateway(cluster)
        val _ = sendAt(Duration.ZERO, gateway, cluster, indicators(6))
        val _ = sendAt(100.milliseconds, gateway, cluster, page(7))
        delay(200.milliseconds)
        gateway.supersede(CommandId.MYSTERY_BOX)
        val later = sendAt(Duration.ZERO, gateway, cluster, page(8))

        assertTrue(later.await().result.isSuccess)
        assertEquals(listOf(8), cluster.of(CommandId.MYSTERY_BOX).map { it.id })
    }

    /** Pages handed over at once are still written in order: only a resend gives way to the queue. */
    @Test
    fun aQueuedPageIsNotDiscardedByTheOneBehindIt() = runTest {
        val cluster = Cluster(this) { write, _ -> listOf(receipt(write, after = 100.milliseconds)) }
        val gateway = gateway(cluster)

        val pages = (7..9).map { sendAt(Duration.ZERO, gateway, cluster, page(it)) }

        assertTrue(pages.all { it.await().result.isSuccess })
        assertEquals(listOf(7, 8, 9), cluster.writes.map { it.id })
    }

    @Test
    fun anotherCommandDoesNotCancelAPage() = runTest {
        val cluster = Cluster(this) { write, _ -> if (write.command == 1) SILENCE else null }
        val gateway = gateway(cluster)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))
        val indicator = sendAt(2_500.milliseconds, gateway, cluster, indicators(8))

        assertIs<ProjectionTimeoutException>(page.await().result.exceptionOrNull())
        assertTrue(indicator.await().result.isSuccess)
        assertEquals(3, cluster.of(CommandId.MYSTERY_BOX).size)
    }

    @Test
    fun theLabGetsTheChannelWithinTheFirstWindow() = runTest {
        for ((asksAt, getsAt) in listOf(500 to 2_000L, 2_500 to 2_500L)) {
            val cluster = Cluster(this) { _, _ -> SILENCE }
            val gateway = gateway(cluster)
            val started = currentTime
            val page = sendAt(Duration.ZERO, gateway, cluster, page(7))
            val queued = sendAt(100.milliseconds, gateway, cluster, page(8).also { it[0] = 2 })
            delay(asksAt.milliseconds)

            val lease = gateway.acquireExclusive("lab")

            assertEquals(getsAt, currentTime - started)
            assertIs<ProjectionSupersededException>(page.await().result.exceptionOrNull())
            assertIs<ControlPointExclusiveHoldException>(queued.await().result.exceptionOrNull())
            assertTrue(gateway.releaseExclusive(lease))
        }
    }

    /** The default policy promises nothing new, neither how it ends nor when. */
    @Test
    fun withASingleAttemptItIsStillATimeout() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }
        val gateway = gateway(cluster, ReceiptRetryPolicy.NONE)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))
        delay(500.milliseconds)
        gateway.supersede(CommandId.MYSTERY_BOX)

        assertIs<ProjectionTimeoutException>(page.await().result.exceptionOrNull())
        assertEquals(2_000, page.await().at)
    }

    private fun TestScope.sendOnceAt(
        at: Duration, gateway: ControlPointGateway, cluster: GattTransport, frame: ByteArray, preempt: Boolean = true
    ) = async {
        delay(at)
        val result = runCatching {
            gateway.dispatchOnce(
                cluster, checkNotNull(CommandId.fromValue(frame[0].toInt())), frame[1].toInt(), frame, 1.seconds, preempt
            )
        }
        Outcome(result, currentTime)
    }

    @Test
    fun dispatchOnceWritesOnceWithItsOwnLimit() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }

        val sent = sendOnceAt(Duration.ZERO, gateway(cluster), cluster, page(7), preempt = false).await()

        assertIs<ProjectionTimeoutException>(sent.result.exceptionOrNull())
        assertEquals(1_000, sent.at)
        assertEquals(1, cluster.writes.size)
    }

    @Test
    fun preemptingEndsWhateverIsInFlightOrQueued() = runTest {
        for (policy in listOf(ReceiptRetryPolicy.NONE, ReceiptRetryPolicy.RESEND_SCREENS)) {
            val cluster = Cluster(this) { write, _ -> if (write.id == 9) null else SILENCE }
            val gateway = gateway(cluster, policy)
            val started = currentTime
            val inFlight = sendAt(Duration.ZERO, gateway, cluster, indicators(7))
            val queued = sendAt(50.milliseconds, gateway, cluster, page(8))

            val sent = sendOnceAt(100.milliseconds, gateway, cluster, indicators(9)).await()

            assertTrue(sent.result.isSuccess)
            for (ended in listOf(inFlight.await(), queued.await(), sent)) assertEquals(100, ended.at - started)
            assertIs<ProjectionSupersededException>(inFlight.await().result.exceptionOrNull())
            assertIs<ProjectionSupersededException>(queued.await().result.exceptionOrNull())
            assertEquals(listOf(7, 9), cluster.writes.map { it.id })
        }
    }

    /** Two GATT writes at once is what the stack refuses, so that one is always let through. */
    @Test
    fun preemptingWaitsForTheGattWriteItself() = runTest {
        val cluster = Cluster(this, writeTakes = { 700.milliseconds }) { write, _ -> if (write.id == 9) null else SILENCE }
        val gateway = gateway(cluster)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))

        val sent = sendOnceAt(100.milliseconds, gateway, cluster, indicators(9)).await()

        assertTrue(sent.result.isSuccess)
        assertIs<ProjectionSupersededException>(page.await().result.exceptionOrNull())
        assertEquals(listOf(7 to 0L, 9 to 700L), cluster.writes.map { it.id to it.at })
    }

    @Test
    fun withoutPreemptingItWaitsItsTurn() = runTest {
        val cluster = Cluster(this) { write, _ ->
            if (write.id == 7) listOf(receipt(write, after = 900.milliseconds)) else null
        }
        val gateway = gateway(cluster)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))

        val sent = sendOnceAt(100.milliseconds, gateway, cluster, indicators(9), preempt = false).await()

        assertTrue(page.await().result.isSuccess)
        assertTrue(sent.result.isSuccess)
        assertEquals(900, sent.at)
    }

    @Test
    fun aRefusedFrameDoesNotPreemptAnything() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }
        val gateway = gateway(cluster)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))

        val refused = sendOnceAt(2_500.milliseconds, gateway, Cluster(this), indicators(9)).await()

        assertIs<CancellationException>(refused.result.exceptionOrNull())
        assertIs<ProjectionTimeoutException>(page.await().result.exceptionOrNull())
        assertEquals(3, cluster.writes.size)
    }

    @Test
    fun theLabRefusesAPreemptingFrameWithoutCuttingTheWindow() = runTest {
        val cluster = Cluster(this) { write, _ ->
            if (write.id == 20) listOf(receipt(write, after = 500.milliseconds)) else SILENCE
        }
        val gateway = gateway(cluster)
        val page = sendAt(Duration.ZERO, gateway, cluster, page(7))
        val lease = async {
            delay(100.milliseconds)
            gateway.acquireExclusive("lab")
        }

        val early = sendOnceAt(200.milliseconds, gateway, cluster, indicators(9)).await()
        assertIs<ControlPointExclusiveHoldException>(early.result.exceptionOrNull())
        assertEquals(2_000, page.await().at)

        val probe = async { gateway.dispatchRaw(lease.await(), 3, 20, indicators(20)) }
        val late = sendOnceAt(100.milliseconds, gateway, cluster, indicators(9)).await()
        assertIs<ControlPointExclusiveHoldException>(late.result.exceptionOrNull())
        assertTrue(probe.await().matched)
    }

    private companion object {
        val SILENCE = emptyList<Reply>()

        fun page(id: Int) = byteArrayOf(1, id.toByte(), 1, 2, 3)
        fun popUp(id: Int) = byteArrayOf(2, id.toByte(), 4, 5, 6, 7)
        fun indicators(id: Int) = byteArrayOf(3, id.toByte(), 0, 1)

        fun receipt(write: Write, status: Int = 0, after: Duration = Duration.ZERO) =
            Reply(after, byteArrayOf(write.payload[0], write.payload[1], status.toByte()))
    }
}
