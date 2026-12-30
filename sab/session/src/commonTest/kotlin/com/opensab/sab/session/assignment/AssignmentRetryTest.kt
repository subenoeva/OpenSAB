package com.opensab.sab.session.assignment

import com.opensab.sab.protocol.assignment.AssignmentBuilder
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the tolerant batch does with each answer, or without one. Records by number: 1 VOLUME_UP,
 * 2 VOLUME_DOWN, 3 PREVIOUS, 4 NEXT, 5 BACK, 6 SELECT, 7 VOLUME_MUTE, 8 MENU, 9 MODE_SAB, 10 MODE_HU
 * and 11 to 27 the colours.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssignmentRetryTest {

    private class Reply(val after: Duration, val bytes: ByteArray)

    private class Write(val at: Long, val payload: ByteArray) {
        /** 0 for END, which carries no number. */
        val record = if (payload.size >= 3) payload[2].toInt() else 0
    }

    /** Answers each write as [script] says for its record and attempt; null means accepted at once. */
    private class Cluster(
        private val scope: TestScope,
        private val arms: Boolean = true,
        private val armsAfter: Duration = Duration.ZERO,
        private val failWriteOf: Pair<Int, Throwable>? = null,
        private val script: (record: Int, attempt: Int) -> List<Reply>? = { _, _ -> null }
    ) : GattTransport {
        val writes = mutableListOf<Write>()
        private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

        fun of(record: Int) = writes.filter { it.record == record }
        val end get() = writes.last().also { assertContentEquals(byteArrayOf(3), it.payload) }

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
            failWriteOf?.let { (record, cause) -> if (record == write.record) return Result.failure(cause) }
            if (write.record == 0) return Result.success(payload)
            val replies = script(write.record, of(write.record).size) ?: listOf(answer(write.record, 0x01))
            for (reply in replies) {
                scope.backgroundScope.launch {
                    delay(reply.after)
                    inbox.send(reply.bytes)
                }
            }
            return Result.success(payload)
        }

        override fun observeNotifications(
            serviceUuid: GattId, characteristicUuid: GattId, onSubscriptionArmed: (suspend () -> Unit)?
        ): Flow<ByteArray> = flow {
            check(arms) { "Unavailable" }
            delay(armsAfter)
            onSubscriptionArmed?.invoke()
            for (value in inbox) emit(value)
        }
    }

    private suspend fun TestScope.assign(cluster: Cluster, manager: AssignmentManager = DefaultAssignmentManager()) =
        manager.executeAssignment(cluster, backgroundScope)

    @Test
    fun aLateAnswerIsNotResent() = runTest {
        val cluster = Cluster(this) { record, _ -> if (record == 3) listOf(answer(3, 0x01, 900.milliseconds)) else null }

        val report = assign(cluster).getOrThrow()

        assertEquals(28, cluster.writes.size)
        assertEquals(0, report.resent)
        assertEquals(27, report.accepted)
    }

    @Test
    fun aLostAnswerIsAskedForAgainWithTheSameBytes() = runTest {
        val cluster = Cluster(this) { record, attempt -> if (record == 3 && attempt == 1) SILENCE else null }

        val report = assign(cluster).getOrThrow()

        val (first, second) = cluster.of(3).also { assertEquals(2, it.size) }
        assertContentEquals(first.payload, second.payload)
        assertEquals(2_000, second.at - first.at)
        assertEquals(1, report.resent)
        assertEquals(27, report.written)
        assertTrue(report.isClean)
    }

    /** `[01, 00, 03, 01, 02]` has the length of an answer, and its function reads as an accepted status. */
    @Test
    fun theEchoOfARecordIsNotItsAnswer() = runTest {
        val cluster = Cluster(this) { record, _ ->
            if (record == 3) listOf(Reply(Duration.ZERO, byteArrayOf(1, 0, 3, 1, 2))) else null
        }

        val report = assign(cluster).getOrThrow()

        assertContentEquals(byteArrayOf(1, 0, 3, 1, 2), cluster.of(3).first().payload)
        assertEquals(3, cluster.of(3).size)
        assertEquals(26, report.accepted)
        assertEquals(listOf(3), report.timedOut)
    }

    @Test
    fun aNotConfirmedAndThenAnAcceptedAreTwoSends() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record != 8 -> null
                attempt == 1 -> listOf(answer(8, 0x00))
                else -> listOf(answer(8, 0x01, 500.milliseconds))
            }
        }

        val report = assign(cluster).getOrThrow()

        val (first, second) = cluster.of(8).also { assertEquals(2, it.size) }
        assertEquals(first.at, second.at)
        assertEquals(500, cluster.of(9).single().at - second.at)
        assertEquals(27, report.accepted)
    }

    @Test
    fun aStaleNotConfirmedCannotAnswerTheNextAttempt() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record != 8 -> null
                attempt == 1 -> listOf(answer(8, 0x00))
                else -> SILENCE
            }
        }

        assign(cluster).getOrThrow()

        assertEquals(3, cluster.of(8).size)
        assertEquals(4_000, cluster.of(9).single().at - cluster.of(8).first().at)
    }

    @Test
    fun aMalformedAnswerIsResentAtOnce() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record != 3 -> null
                attempt == 1 -> listOf(Reply(Duration.ZERO, byteArrayOf(1, 0, 3)), answer(3, 0x01, 700.milliseconds))
                else -> SILENCE
            }
        }

        val report = assign(cluster).getOrThrow()

        val (first, second) = cluster.of(3).also { assertEquals(2, it.size) }
        assertEquals(first.at, second.at)
        assertEquals(700, cluster.of(4).single().at - second.at, "the answer to the first send is as good")
        assertEquals(27, report.accepted)
    }

    private fun assertEquals(message: String, expected: Long, actual: Long) = assertEquals(expected, actual, message)

    @Test
    fun anAnswerToAnEarlierRecordCorrectsItAndNothingElse() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record == 5 -> if (attempt == 2) listOf(answer(5, 0x00)) else SILENCE
                record == 7 -> listOf(answer(5, 0x01, 100.milliseconds), answer(7, 0x01, 500.milliseconds))
                else -> null
            }
        }

        val report = assign(cluster).getOrThrow()

        assertEquals(3, cluster.of(5).size)
        assertEquals(1, cluster.of(7).size)
        assertEquals(500, cluster.of(8).single().at - cluster.of(7).single().at)
        assertEquals(27, report.accepted)
        assertTrue(report.isClean)
    }

    @Test
    fun anUnknownStatusIsSentOnce() = runTest {
        val cluster = Cluster(this) { record, _ -> if (record == 6) listOf(answer(6, 0x42)) else null }

        val report = assign(cluster).getOrThrow()

        assertEquals(1, cluster.of(6).size)
        assertEquals(0x42, report.rejected.single().rawStatus)
    }

    @Test
    fun aBlindBatchWritesEachRecordOnce() = runTest {
        val cluster = Cluster(this, arms = false)

        val report = assign(cluster).getOrThrow()

        assertEquals(28, cluster.writes.size)
        assertEquals(27, report.timedOut.size)
        assertEquals(0, cluster.end.at)
    }

    @Test
    fun aWriteFailureIsNotRetried() = runTest {
        val cause = IllegalStateException("GATT refused the write")
        val cluster = Cluster(this, failWriteOf = 4 to cause)

        assertSame(cause, assign(cluster).exceptionOrNull())
        assertEquals(4, cluster.writes.size)
    }

    private fun TestScope.timed(resultTimeout: Duration = 2.seconds) =
        DefaultAssignmentManager(resultTimeout, 2.seconds, testScheduler.timeSource)

    @Test
    fun aMuteClusterIsLeftBehindInUnderFourteenSeconds() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }

        val report = assign(cluster, timed()).getOrThrow()

        assertEquals(13_800, cluster.end.at, "three sends of 2 s and 26 records of 300 ms")
        assertEquals(30, cluster.writes.size)
        assertTrue(report.degraded)
    }

    /** A stack that hands back what was written is as mute as one that says nothing. */
    @Test
    fun anEchoIsStillSilence() = runTest {
        val cluster = Cluster(this) { record, _ -> listOf(Reply(Duration.ZERO, RECORDS[record - 1])) }

        assign(cluster, timed()).getOrThrow()

        assertEquals(13_800, cluster.end.at)
    }

    @Test
    fun anAnswerOfAnyKindResetsTheSilence() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record == 1 -> if (attempt == 3) listOf(answer(1, 0x00)) else SILENCE
                record == 2 && attempt == 1 -> SILENCE
                else -> null
            }
        }

        val report = assign(cluster, timed()).getOrThrow()

        val (first, second) = cluster.of(2).also { assertEquals(2, it.size) }
        assertEquals(2_000, second.at - first.at)
        assertFalse(report.degraded)
    }

    @Test
    fun threeSilencesInARowDegrade() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            when {
                record == 1 || record == 2 -> SILENCE
                record == 4 && attempt == 1 -> SILENCE
                else -> null
            }
        }

        val report = assign(cluster, timed()).getOrThrow()

        assertEquals(300, cluster.of(3).first().at - cluster.of(2).first().at)
        val (first, second) = cluster.of(4).also { assertEquals(2, it.size) }
        assertEquals(2_000, second.at - first.at, "the answer to record 3 brings the full wait back")
        assertTrue(report.degraded)
    }

    /** Six answers of 1.9 s and 0.6 s of the seventh are the 12 s; what comes late still counts. */
    @Test
    fun aSlowClusterSpendsExactlyTheBudget() = runTest {
        val cluster = Cluster(this) { record, _ -> listOf(answer(record, 0x01, 1_900.milliseconds)) }

        val report = assign(cluster, timed()).getOrThrow()

        assertEquals(18_300, cluster.end.at)
        assertEquals(21, report.accepted)
        assertEquals((22..27).toList(), report.timedOut)
        assertTrue(report.degraded)
    }

    @Test
    fun aShorterResultTimeoutAlsoBoundsTheDegradedWait() = runTest {
        val cluster = Cluster(this) { _, _ -> SILENCE }

        assign(cluster, timed(resultTimeout = 100.milliseconds)).getOrThrow()

        assertEquals(2_900, cluster.end.at)
    }

    /** The BTU drops a link that does nothing useful for about 39 s. */
    @Test
    fun theWorstCaseStaysUnderTheLinkLimit() = runTest {
        val cluster = Cluster(this, armsAfter = 1_999.milliseconds) { record, _ ->
            if (record <= 6) listOf(answer(record, 0x01, 1_900.milliseconds)) else SILENCE
        }

        assign(cluster, timed()).getOrThrow()

        assertTrue(cluster.end.at in 12_000..22_100, "END at ${cluster.end.at}")
    }

    /** Without END the BTU does not take the batch, so a session with no handlebar never opens. */
    @Test
    fun aRejectedEssentialEndsTheBatchWithoutEnd() = runTest {
        for (status in listOf(0x0B, 0x0C)) {
            val cluster = Cluster(this) { record, _ -> if (record == 6) listOf(answer(6, status)) else null }

            val failure = assertIs<AssignmentRejectedException>(assign(cluster).exceptionOrNull())

            assertEquals(status, failure.rejected.single().rawStatus)
            assertEquals(6, failure.rejected.single().requestId)
            assertEquals((1..27).toList(), cluster.writes.map { it.record })
        }
    }

    @Test
    fun aLateRejectionOfAnEssentialCountsToo() = runTest {
        val cluster = Cluster(this) { record, _ ->
            when (record) {
                5 -> SILENCE
                7 -> listOf(answer(5, 0x0C), answer(7, 0x01, 100.milliseconds))
                else -> null
            }
        }

        val failure = assertIs<AssignmentRejectedException>(assign(cluster, timed()).exceptionOrNull())

        assertEquals(5, failure.rejected.single().requestId)
        assertTrue(cluster.of(0).isEmpty())
    }

    @Test
    fun aRejectedColourDoesNotStopTheSession() = runTest {
        val cluster = Cluster(this) { record, _ -> if (record == 11) listOf(answer(11, 0x0C)) else null }

        val report = assign(cluster).getOrThrow()

        assertEquals(1, cluster.of(0).size)
        assertEquals(11, report.rejected.single().requestId)
        assertTrue(report.unconfirmedEssentials.isEmpty())
    }

    @Test
    fun anUnconfirmedMenuIsSentThreeTimesAndReported() = runTest {
        val cluster = Cluster(this) { record, _ -> if (record == 8) listOf(answer(8, 0x00)) else null }

        val report = assign(cluster).getOrThrow()

        assertEquals(3, cluster.of(8).size)
        assertEquals(1, cluster.of(0).size)
        assertEquals(listOf(FunctionId.MENU), report.unconfirmedEssentials)
    }

    @Test
    fun anUnknownStatusOnAnEssentialIsReported() = runTest {
        val cluster = Cluster(this) { record, _ -> if (record == 6) listOf(answer(6, 0x42)) else null }

        val report = assign(cluster).getOrThrow()

        assertEquals(1, cluster.of(6).size)
        assertEquals(1, cluster.of(0).size)
        assertEquals(listOf(FunctionId.SELECT), report.unconfirmedEssentials)
    }

    @Test
    fun anEssentialDroppedByTheDegradedModeGetsOneLastSend() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            if (record == 1 || record == 2 || (record == 3 && attempt == 1)) SILENCE else null
        }

        val report = assign(cluster, timed()).getOrThrow()

        assertEquals(listOf(27, 3, 0), cluster.writes.takeLast(3).map { it.record })
        assertEquals(2, cluster.of(3).size)
        assertEquals(1, cluster.of(2).size)
        assertTrue(report.unconfirmedEssentials.isEmpty())
    }

    /** Record 3 spends 6 s and record 9 another 2, which leaves two last sends and none for record 6. */
    @Test
    fun theLastSendsComeOutOfTheBudgetToo() = runTest {
        val cluster = Cluster(this) { record, attempt ->
            if (record in 3..6 || (record == 9 && attempt == 1)) SILENCE else null
        }

        val report = assign(cluster, timed()).getOrThrow()

        assertEquals(listOf(3, 2, 2, 1), (3..6).map { cluster.of(it).size })
        assertEquals(12_900, cluster.end.at)
        assertEquals(
            listOf(FunctionId.PREVIOUS, FunctionId.NEXT, FunctionId.BACK, FunctionId.SELECT),
            report.unconfirmedEssentials
        )
    }

    private companion object {
        val SILENCE = emptyList<Reply>()
        val RECORDS = AssignmentBuilder.buildStandardAssignmentSequence().map { it.encode() }

        fun answer(record: Int, status: Int, after: Duration = Duration.ZERO) =
            Reply(after, byteArrayOf(RECORDS[record - 1][0], 0, record.toByte(), status.toByte()))
    }
}
