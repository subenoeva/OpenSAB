package com.opensab.sab.session.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class GattBringUpTest {

    private val link = GattLink()
    private val steps = ScriptedSteps()
    private val states = mutableListOf<BleConnectionState>()

    private fun bringUp(connectTimeout: Duration) =
        GattBringUp(link, SerializedGattQueue(), steps, connectTimeout) { steps.trace += "linked" }

    private suspend fun connect(connectTimeout: Duration = GattBringUp.CONNECT_TIMEOUT): Result<Unit> {
        assertTrue(link.connecting())
        return bringUp(connectTimeout).run()
    }

    private fun assertGivenUp() {
        assertEquals(1, steps.closed)
        assertEquals(BleConnectionState.Disconnected, link.state.value)
    }

    @Test
    fun aLinkThatAnswersEverythingIsReady() = runTest {
        assertEquals(Result.success(Unit), connect())

        assertTrue(link.isConnected)
        assertEquals(0, steps.closed)
    }

    /** `withTimeout` would leave here as a cancellation, and nobody closes anything for one of those. */
    @Test
    fun aConnectionNobodyAnswersIsAFailureAndNotACancellation() = runTest {
        steps.onConnect = { awaitCancellation() }

        val failure = connect().exceptionOrNull()

        assertTrue("got $failure", failure is BleTimeoutException)
        assertEquals("GATT connect", (failure as BleTimeoutException).operation)
        assertEquals(15_000, testScheduler.currentTime)
        assertGivenUp()
    }

    @Test
    fun aRecoveryWaitsForTheLinkAsLongAsItIsTold() = runTest {
        steps.onConnect = { awaitCancellation() }

        val failure = connect(connectTimeout = 42.seconds).exceptionOrNull()

        assertTrue("got $failure", failure is BleTimeoutException)
        assertEquals(42_000, testScheduler.currentTime)
        assertGivenUp()
    }

    @Test
    fun onlyTheConnectionGetsTheLongerLimit() = runTest {
        steps.onConnect = { delay(1.seconds) }
        steps.onDiscover = { delay(12.seconds) }
        assertTrue(connect(connectTimeout = 2.seconds).isSuccess)
        assertEquals(13_000, testScheduler.currentTime)
        link.lost()

        steps.reset()
        steps.onDiscover = { awaitCancellation() }
        steps.onInventory = { null }
        assertTrue(connect(connectTimeout = 42.seconds).exceptionOrNull() is BleTimeoutException)
        assertEquals(33_000, testScheduler.currentTime)
    }

    @Test
    fun theLinkIsToldBeforeAnythingIsAskedOfIt() = runTest {
        assertTrue(connect().isSuccess)

        assertEquals(listOf("connect", "linked", "mtu", "discover"), steps.trace)
    }

    @Test
    fun aLinkThatNeverComesIsNotTold() = runTest {
        steps.onConnect = { awaitCancellation() }

        assertTrue(connect().isFailure)

        assertEquals(listOf("connect"), steps.trace)
    }

    @Test
    fun aSlowDiscoveryConnects() = runTest {
        steps.onDiscover = { delay(12.seconds) }

        assertTrue(connect().isSuccess)
        assertTrue(link.isConnected)
    }

    /** The stack can lose the callback of a discovery that did finish. */
    @Test
    fun aDiscoveryThatNeverEndsGoesOnWithACompleteInventory() = runTest {
        steps.onDiscover = { awaitCancellation() }

        assertTrue(connect().isSuccess)
        assertTrue(link.isConnected)
        assertEquals(20_000, testScheduler.currentTime)
    }

    @Test
    fun aDiscoveryThatNeverEndsFailsWithAnIncompleteOne() = runTest {
        steps.onDiscover = { awaitCancellation() }
        steps.onInventory = { completeInventory().without(GattIds.CHAR_SECURITY_STATUS) }

        val failure = connect().exceptionOrNull()

        assertTrue("got $failure", failure is BleTimeoutException)
        assertGivenUp()
    }

    @Test
    fun aDiscoveryTheStackRefusesIsNotRescued() = runTest {
        val refusal = GattOperationFailedException("Service discovery", 0x85)
        steps.onDiscover = { throw refusal }

        assertEquals(refusal, connect().exceptionOrNull())
        assertGivenUp()
    }

    @Test
    fun cancellingAtAnyStageClosesTheGatt() = runTest {
        val stages = mapOf<String, () -> Unit>(
            "connecting" to { steps.onConnect = { awaitCancellation() } },
            "negotiating the MTU" to { steps.onMtu = { awaitCancellation() } },
            "discovering" to { steps.onDiscover = { awaitCancellation() } },
        )
        for ((stage, arrange) in stages) {
            steps.reset()
            arrange()

            cancelAfterThreeSeconds(stage)

            assertEquals(stage, 1, steps.closed)
            assertEquals(stage, BleConnectionState.Disconnected, link.state.value)
        }
        steps.reset()
        assertTrue("the next connection starts clean", connect().isSuccess)
    }

    private suspend fun TestScope.cancelAfterThreeSeconds(stage: String) {
        val attempt = async { connect() }
        advanceTimeBy(3.seconds)
        runCurrent()
        assertTrue(stage, attempt.isActive)
        attempt.cancel()
        try {
            throw AssertionError("$stage: the cancellation was swallowed, got ${attempt.await()}")
        } catch (_: CancellationException) {
            attempt.join()
        }
    }

    @Test
    fun aLinkLostWhileDiscoveringIsNotASuccess() = runTest {
        steps.onDiscover = { link.lost() }

        assertLostAndNeverConnected()
    }

    @Test
    fun aLinkLostDuringTheRescueIsNotASuccess() = runTest {
        steps.onDiscover = { awaitCancellation() }
        steps.onInventory = { link.lost(); completeInventory() }

        assertLostAndNeverConnected()
        assertEquals(20_000, testScheduler.currentTime)
    }

    @Test
    fun aLinkLostWhileConnectingGoesNoFurther() = runTest {
        steps.onConnect = { link.lost() }

        assertLostAndNeverConnected()
        assertEquals(0, steps.mtuRequests)
    }

    private suspend fun TestScope.assertLostAndNeverConnected() {
        val watcher = backgroundScope.async(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            link.state.collect { states += it }
        }
        val failure = connect().exceptionOrNull()
        watcher.cancel()

        assertTrue("got $failure", failure is BleDisconnectedException)
        assertTrue("got $states", states.none { it is BleConnectionState.Connected })
        assertGivenUp()
    }

    @Test
    fun aShortMtuIsSurvivable() = runTest {
        steps.onMtu = { Result.failure(BleTimeoutException("MTU request")) }

        assertTrue(connect().isSuccess)
        assertTrue(link.isConnected)
    }

    @Test
    fun aLinkLostDuringTheMtuIsNot() = runTest {
        val lost = BleDisconnectedException()
        steps.onMtu = { Result.failure(lost) }

        assertEquals(lost, connect().exceptionOrNull())
        assertGivenUp()
    }

    private class ScriptedSteps : GattLinkSteps {
        var onConnect: suspend () -> Unit = {}
        var onMtu: suspend () -> Result<Int> = { Result.success(247) }
        var onDiscover: suspend () -> Unit = {}
        var onInventory: () -> GattInventorySnapshot? = { completeInventory() }
        var closed = 0
        var mtuRequests = 0

        fun reset() {
            onConnect = {}
            onMtu = { Result.success(247) }
            onDiscover = {}
            closed = 0
        }

        val trace = mutableListOf<String>()

        override suspend fun connect() {
            trace += "connect"
            onConnect()
        }

        override suspend fun requestMtu(): Result<Int> {
            mtuRequests++
            trace += "mtu"
            return onMtu()
        }
        override suspend fun discoverServices() {
            trace += "discover"
            onDiscover()
        }
        override fun inventory() = onInventory()
        override fun close() {
            closed++
        }
    }
}
