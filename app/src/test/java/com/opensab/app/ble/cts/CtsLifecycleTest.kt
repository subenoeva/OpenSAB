package com.opensab.app.ble.cts

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class CtsLifecycleTest {

    private val closed = mutableListOf<String>()
    private val lifecycle = CtsLifecycle<String> { closed += it }

    private fun begin(server: String? = null) = lifecycle.begin()!!.also { run -> server?.let(run::opened) }

    private suspend fun TestScope.assertAnswer(expected: Boolean, atMillis: Long = currentTime) {
        assertEquals(expected, lifecycle.await(1.seconds))
        assertEquals(atMillis, currentTime)
    }

    @Test
    fun anAnswerBeforeAnybodyWaitsIsKept() = runTest {
        begin("A").settle(true)

        assertAnswer(true)
    }

    @Test
    fun aFailureAnswersAtOnce() = runTest {
        val run = begin("A")
        val waiting = async { lifecycle.await(1.seconds) }
        runCurrent()

        run.settle(false)

        assertFalse(waiting.await())
        assertAnswer(false, atMillis = 0)
    }

    @Test
    fun aServiceNeverAddedIsAnsweredAfterASecond() = runTest {
        begin("A")

        assertAnswer(false, atMillis = 1_000)
        assertEquals("A", lifecycle.server)
        assertTrue(closed.isEmpty())
    }

    @Test
    fun anOldCallbackDoesNotAnswerForTheNewServer() = runTest {
        val old = begin("A")
        lifecycle.end()
        begin("B")

        old.settle(true)

        assertAnswer(false, atMillis = 1_000)
    }

    @Test
    fun anOldFailureDoesNotCloseTheNewServer() {
        val old = begin("A")
        lifecycle.end()
        begin("B")

        old.settle(false)

        assertEquals("B", lifecycle.server)
        assertEquals(listOf("A"), closed)
    }

    @Test
    fun aFailureThatComesLateClosesItsOwnServer() {
        begin("A").settle(false)

        assertEquals(listOf("A"), closed)
        assertNull(lifecycle.server)
        assertNotNull(lifecycle.begin())
    }

    @Test
    fun bluetoothGoingOffForAnOldStartSparesTheNewOne() = runTest {
        val old = begin("A")
        lifecycle.end()
        begin("B").settle(true)

        old.endIfCurrent()

        assertFalse(old.isCurrent)
        assertEquals("B", lifecycle.server)
        assertEquals(listOf("A"), closed)
        assertAnswer(true)
    }

    @Test
    fun endingTheCurrentOneClosesIt() = runTest {
        begin("A")
        lifecycle.end()
        val current = begin("B")
        val waiting = async { lifecycle.await(1.seconds) }
        runCurrent()

        repeat(2) { current.endIfCurrent() }

        assertEquals(listOf("A", "B"), closed)
        assertNull(lifecycle.server)
        assertFalse(waiting.await())
        assertEquals(0L, currentTime)
    }

    @Test
    fun aServerIsClosedOnce() {
        begin("A").settle(false)
        lifecycle.end()

        assertEquals(listOf("A"), closed)
    }

    @Test
    fun aServerOpenedAfterItsEndIsClosed() {
        val run = begin()
        run.endIfCurrent()

        run.opened("A")

        assertEquals(listOf("A"), closed)
        assertNull(lifecycle.server)
    }

    @Test
    fun onlyOneRunsAtATime() {
        begin("A")

        assertNull(lifecycle.begin())
    }

    @Test
    fun withoutAStartNobodyWaits() = runTest {
        assertAnswer(false, atMillis = 0)
    }
}
