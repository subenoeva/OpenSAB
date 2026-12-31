package com.opensab.sab.session

import com.opensab.sab.session.ble.BleTimeoutException
import com.opensab.sab.session.ble.DeviceBonder
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.ble.NotBondedException
import com.opensab.sab.session.crypto.SecuritySession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** Which orders may put a pairing dialog in front of the rider. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionPairingTest {

    /** What each attempt was allowed to do. */
    private val allowed = mutableListOf<Boolean>()
    private val results = ArrayDeque<Result<Unit>>()
    private val linkFailures = ArrayDeque<Throwable>()

    /** Holds the attempts at the link while it is not complete. */
    private var link = CompletableDeferred(Unit)
    private var live: SabSession? = null

    private val bonder = object : DeviceBonder {
        override suspend fun ensureBonded(macAddress: String) = error("Nobody said whether it may pair")

        override suspend fun ensureBonded(macAddress: String, allowPairing: Boolean): Result<Unit> {
            allowed += allowPairing
            return results.removeFirstOrNull() ?: Result.success(Unit)
        }
    }

    private val pipeline = object : SessionPipeline {
        override suspend fun open(
            session: SabSession,
            transport: GattTransport,
            report: (ConnectionStep) -> Unit
        ): SabSessionState.Connected {
            live = session
            return SabSessionState.Connected(RecoveryRig.vehicle(session.macAddress), SecuritySession(session.macAddress, ByteArray(16)))
        }

        override fun announceOpened(session: SabSession) = Unit
        override fun announceClosing(session: SabSession) = Unit
    }

    private fun TestScope.controller() = SabSessionController(
        bonder = bonder,
        links = LinkOpener {
            link.await()
            linkFailures.removeFirstOrNull()?.let { failure -> Result.failure(failure) } ?: Result.success(MockGattTransport())
        },
        pipeline = pipeline,
        participants = emptyList(),
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        reconnect = ReconnectPolicy(listOf(2.seconds)),
        presence = VehiclePresence { MutableStateFlow(true) },
        alertOngoing = { false },
        recovery = LinkRecoveryPolicy.ANDROID,
        timeSource = testScheduler.timeSource
    )

    private fun TestScope.start(controller: SabSessionController, origin: SessionOrigin) {
        controller.submit(SessionCommand.Start(RecoveryRig.MAC, origin, 1, SessionAttemptId.next()))
        runCurrent()
    }

    private fun TestScope.loseLink() {
        checkNotNull(live).requestClose(CloseReason.LINK_LOST)
        runCurrent()
    }

    @Test
    fun onlyWhatThePersonAsksForMayPair() {
        val expected = mapOf(SessionOrigin.RECEIVER to false, SessionOrigin.SCANNER to true, SessionOrigin.DASHBOARD to true)
        assertEquals(SessionOrigin.entries.toSet(), expected.keys)
        for ((origin, mayPair) in expected) runTest {
            allowed.clear()
            start(controller(), origin)

            assertEquals("$origin", listOf(mayPair), allowed)
        }
    }

    @Test
    fun aRecoveryNeverPairs() = runTest {
        val controller = controller()
        start(controller, SessionOrigin.DASHBOARD)

        loseLink()

        assertTrue(controller.state.value is SabSessionState.Connected)
        assertEquals(listOf(true, false), allowed)
    }

    @Test
    fun whoJoinsAnAttemptOfTheReceiverLetsTheNextOnePair() = runTest {
        link = CompletableDeferred()
        linkFailures += BleTimeoutException()
        val controller = controller()
        start(controller, SessionOrigin.RECEIVER)
        start(controller, SessionOrigin.SCANNER)

        link.complete(Unit)
        advanceTimeBy(2.seconds)
        runCurrent()

        assertEquals(listOf(false, true), allowed)
    }

    @Test
    fun aMissingBondIsNotTriedAgain() = runTest {
        results += Result.failure(NotBondedException(RecoveryRig.MAC))
        val controller = controller()
        start(controller, SessionOrigin.RECEIVER)
        advanceTimeBy(60.seconds)
        runCurrent()

        assertTrue((controller.state.value as SabSessionState.Error).cause is NotBondedException)
        assertEquals(1, allowed.size)
    }

    @Test
    fun aBondLostDuringARecoveryEndsIt() = runTest {
        val controller = controller()
        start(controller, SessionOrigin.SCANNER)
        results += Result.failure(NotBondedException(RecoveryRig.MAC))

        loseLink()
        advanceTimeBy(60.seconds)
        runCurrent()

        assertTrue((controller.state.value as SabSessionState.Error).cause is NotBondedException)
        assertEquals(2, allowed.size)
        assertEquals(true, controller.failure.value?.afterConnected)
    }
}
