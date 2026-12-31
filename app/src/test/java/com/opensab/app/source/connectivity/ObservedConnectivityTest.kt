package com.opensab.app.source.connectivity

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ObservedConnectivityTest {

    /** The system: what it is asked, in order, and the callback it was given. */
    private class FakeNetwork(
        var validated: () -> Boolean = { true },
        val onRegister: ((Boolean) -> Unit) -> Unit = {}
    ) : DefaultNetwork {
        val calls = mutableListOf<String>()
        lateinit var tell: (Boolean) -> Unit

        override fun register(onChange: (Boolean) -> Unit): AutoCloseable {
            calls += "register"
            tell = onChange
            onRegister(onChange)
            return AutoCloseable { calls += "close" }
        }

        override fun isValidatedNow(): Boolean {
            calls += "read"
            return validated()
        }
    }

    private fun TestScope.look(flow: Flow<Boolean>): Job =
        backgroundScope.launch { flow.collect {} }.also { runCurrent() }

    @Test
    fun aPhoneAlreadyOfflineIsSeenWithoutACallback() = runTest {
        val source = ObservedConnectivity(backgroundScope, FakeNetwork(validated = { false }))
        look(source.isOnline)

        assertEquals(false, source.isOnline.value)
    }

    @Test
    fun itReadsTheStateOnlyAfterRegistering() = runTest {
        val network = FakeNetwork()
        look(ObservedConnectivity(backgroundScope, network).isOnline)

        assertEquals(listOf("register", "read"), network.calls)
    }

    @Test
    fun aLossDuringTheFirstReadingIsNotOverwritten() = runTest {
        lateinit var network: FakeNetwork
        lateinit var system: Thread
        network = FakeNetwork(validated = {
            system = thread { network.tell(false) }
            // The loss is told while the answer from before it is still on its way.
            system.join(100)
            true
        })
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline)
        system.join()
        runCurrent()

        assertEquals(false, source.isOnline.value)
        advanceTimeBy(2.seconds)
        assertEquals(false, source.isOnline.value)
        assertEquals(1, network.calls.count { it == "read" })
    }

    @Test
    fun aCallbackInsideRegisterWins() = runTest {
        val network = FakeNetwork(onRegister = { it(false) })
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline)

        assertEquals(false, source.isOnline.value)
        assertEquals(listOf("register"), network.calls)
    }

    @Test
    fun aLossBeforeTheSystemTookTheRegistrationIsSeenOnTheSecondLook() = runTest {
        val network = FakeNetwork()
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline)
        assertEquals(true, source.isOnline.value)

        network.validated = { false }
        advanceTimeBy(999.milliseconds)
        runCurrent()
        assertEquals(true, source.isOnline.value)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(false, source.isOnline.value)
    }

    @Test
    fun aCallbackMakesTheSecondLookNeedless() = runTest {
        val network = FakeNetwork()
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline)

        network.tell(true)
        network.validated = { false }
        advanceTimeBy(5.seconds)

        assertEquals(true, source.isOnline.value)
        assertEquals(listOf("register", "read"), network.calls)
    }

    @Test
    fun nothingIsToldAfterClosing() = runTest {
        val network = FakeNetwork()
        val source = ObservedConnectivity(backgroundScope, network)
        val watching = look(source.isOnline)
        watching.cancel()
        runCurrent()

        network.tell(false)
        runCurrent()
        advanceTimeBy(5.seconds)

        assertEquals(true, source.isOnline.value)
        assertEquals(listOf("register", "read", "close"), network.calls)
    }

    @Test
    fun aFailureToRegisterCountsAsOnline() = runTest {
        val network = FakeNetwork(validated = { false }, onRegister = { throw SecurityException("no permission") })
        val source = ObservedConnectivity(backgroundScope, network)
        val watching = look(source.isOnline)
        advanceTimeBy(5.seconds)
        assertEquals(true, source.isOnline.value)

        watching.cancel()
        runCurrent()
        assertEquals(listOf("register"), network.calls)
    }

    @Test
    fun aFailureToReadClosesNothingAndCountsAsOnline() = runTest {
        val network = FakeNetwork(validated = { throw SecurityException("no permission") })
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline)
        assertEquals(true, source.isOnline.value)
        assertEquals(false, "close" in network.calls)

        network.tell(false)
        runCurrent()
        assertEquals(false, source.isOnline.value)
    }

    @Test
    fun aFailureToCloseGoesNoFurther() = runTest {
        val network = object : DefaultNetwork {
            override fun register(onChange: (Boolean) -> Unit) = AutoCloseable { error("not registered") }
            override fun isValidatedNow() = false
        }
        val source = ObservedConnectivity(backgroundScope, network)
        look(source.isOnline).cancel()
        runCurrent()

        look(source.isOnline)
        assertEquals(false, source.isOnline.value)
    }

    @Test
    fun itObservesOnlyWhileSomebodyLooks() = runTest {
        val network = FakeNetwork()
        val source = ObservedConnectivity(backgroundScope, network)
        runCurrent()
        assertEquals(emptyList<String>(), network.calls)

        val first = look(source.isOnline)
        val second = look(source.isOnline)
        assertEquals(1, network.calls.count { it == "register" })
        first.cancel()
        runCurrent()
        assertEquals(0, network.calls.count { it == "close" })
        second.cancel()
        runCurrent()
        assertEquals(1, network.calls.count { it == "close" })
    }

    @Test
    fun aNewSessionDoesNotInheritTheLastAnswer() = runTest {
        val network = FakeNetwork(validated = { false })
        val source = ObservedConnectivity(backgroundScope, network)
        val watching = look(source.isOnline)
        assertEquals(false, source.isOnline.value)

        watching.cancel()
        runCurrent()
        assertEquals(true, source.isOnline.value)
    }
}
