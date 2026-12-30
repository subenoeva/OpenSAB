package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattTransport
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
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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

    private companion object {
        val SILENCE = emptyList<Reply>()

        fun page(id: Int) = byteArrayOf(1, id.toByte(), 1, 2, 3)
        fun popUp(id: Int) = byteArrayOf(2, id.toByte(), 4, 5, 6, 7)
        fun indicators(id: Int) = byteArrayOf(3, id.toByte(), 0, 1)

        fun receipt(write: Write, status: Int = 0, after: Duration = Duration.ZERO) =
            Reply(after, byteArrayOf(write.payload[0], write.payload[1], status.toByte()))
    }
}
