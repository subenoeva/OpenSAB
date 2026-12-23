package com.opensab.app.source.music

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationListenerLinkTest {

    private var granted = true
    private val asks = mutableListOf<Long>()
    private val listener = Any()

    @Test
    fun `a listener that is let go is asked back once, after Android had its chance`() = runTest {
        val link = link()
        link.onConnected(listener)
        link.onDisconnected(listener)

        pass(NotificationListenerLink.SETTLE - 1.seconds)
        assertEquals(0, asks.size)
        pass(2.seconds)
        assertEquals(1, asks.size)
        pass(3.hours)
        assertEquals(1, asks.size)
    }

    @Test
    fun `one that comes back by itself is not asked for`() = runTest {
        val link = link()
        link.onConnected(listener)
        link.onDisconnected(listener)
        pass(5.seconds)
        link.onConnected(Any())
        pass(1.hours)
        assertEquals(0, asks.size)
    }

    @Test
    fun `a session asks for a listener that is not there, and only then`() = runTest {
        val link = link()
        link.ensureConnected()
        pass(1.hours)
        assertEquals(1, asks.size)

        link.onConnected(listener)
        link.ensureConnected()
        pass(1.hours)
        assertEquals(1, asks.size)
    }

    @Test
    fun `without the permission nothing is asked`() = runTest {
        val link = link()
        link.onConnected(listener)
        granted = false
        link.onDisconnected(listener)
        link.ensureConnected()
        pass(1.hours)
        assertEquals(0, asks.size)
    }

    @Test
    fun `a listener that never holds is not asked for in a loop`() = runTest {
        lateinit var link: NotificationListenerLink
        link = link(onAsk = {
            link.onConnected(listener)
            link.onDisconnected(listener)
        })
        link.ensureConnected()
        repeat(3600) {
            if (it % 10 == 0) link.ensureConnected()
            pass(1.seconds)
        }
        assertEquals(true, asks.size in 2..13)
        assertEquals(true, asks.zipWithNext { a, b -> b - a }.all { it >= NotificationListenerLink.MIN_GAP.inWholeMilliseconds })
    }

    @Test
    fun `the goodbye of an old listener does not undo the new one`() = runTest {
        val link = link()
        link.onConnected(listener)
        link.onConnected(Any())
        link.onDisconnected(listener)
        link.ensureConnected()
        pass(1.hours)
        assertEquals(0, asks.size)
    }

    @Test
    fun `a request Android refuses does not stop the next one`() = runTest {
        val link = link(onAsk = { throw SecurityException() })
        link.ensureConnected()
        pass(1.hours)
        link.ensureConnected()
        pass(1.hours)
        assertEquals(2, asks.size)
    }

    private fun TestScope.link(onAsk: () -> Unit = {}) = NotificationListenerLink(
        isGranted = { granted },
        requestRebind = {
            asks += currentTime
            onAsk()
        },
        scope = backgroundScope,
        nowMillis = { currentTime },
    )

    private fun TestScope.pass(time: Duration) = advanceTimeBy(time)
}
