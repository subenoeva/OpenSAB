package com.opensab.app.source.music

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationListenerLinkTest {

    private var granted = true
    private val asks = mutableListOf<Long>()
    private val listener = Any()

    private companion object {
        /** Far more than a free call takes. One that is held is still there after it. */
        const val WAIT_MILLIS = 500L
    }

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

    @Test
    fun `a permission that cannot be read is no permission, and the next session asks`() = runTest {
        var fails = true
        val link = link(onIsGranted = { if (fails) throw SecurityException() })
        link.ensureConnected()
        pass(1.minutes)
        assertEquals(0, asks.size)
        fails = false
        link.ensureConnected()
        pass(1.minutes)
        assertEquals(1, asks.size)
    }

    @Test
    fun `one that connects while the permission is being read is not asked for`() = runTest {
        var connecting: Thread? = null
        lateinit var link: NotificationListenerLink
        link = link(onIsGranted = { connecting = thread { link.onConnected(listener) }.apply { join(WAIT_MILLIS) } })
        link.ensureConnected()
        pass(1.hours)
        connecting!!.join()
        assertEquals(0, asks.size)
    }

    @Test
    fun `neither a connection nor a session waits for the request to be over`() = runTest {
        var connectionWaited = true
        var sessionWaited = true
        lateinit var link: NotificationListenerLink
        link = link(onAsk = {
            connectionWaited = thread { link.onConnected(listener) }.apply { join(WAIT_MILLIS) }.isAlive
            sessionWaited = thread { link.ensureConnected() }.apply { join(WAIT_MILLIS) }.isAlive
        })
        link.ensureConnected()
        pass(1.minutes)
        assertFalse("the main thread waited for the request", connectionWaited)
        assertFalse("the session waited for the request", sessionWaited)
        pass(1.hours)
        assertEquals(1, asks.size)
    }

    @Test
    fun `reading the permission does not hold a session that starts`() = runTest {
        var sessionWaited = true
        lateinit var link: NotificationListenerLink
        link = link(onIsGranted = {
            sessionWaited = thread { link.ensureConnected() }.apply { join(WAIT_MILLIS) }.isAlive
        })
        link.ensureConnected()
        pass(1.minutes)
        assertFalse(sessionWaited)
    }

    @Test
    fun `a goodbye while an old request is being decided starts its own wait`() = runTest {
        lateinit var link: NotificationListenerLink
        var first = true
        link = link(onIsGranted = {
            if (first) {
                first = false
                thread {
                    link.onConnected(listener)
                    link.onDisconnected(listener)
                }.join(WAIT_MILLIS)
            }
        })
        link.ensureConnected()
        pass(NotificationListenerLink.SETTLE + 1.seconds)
        assertEquals(0, asks.size)
        pass(NotificationListenerLink.SETTLE)
        assertEquals(1, asks.size)
    }

    private fun TestScope.link(onIsGranted: () -> Unit = {}, onAsk: () -> Unit = {}) = NotificationListenerLink(
        isGranted = {
            onIsGranted()
            granted
        },
        requestRebind = {
            asks += currentTime
            onAsk()
        },
        scope = backgroundScope,
        nowMillis = { currentTime },
    )

    private fun TestScope.pass(time: Duration) = advanceTimeBy(time)
}
