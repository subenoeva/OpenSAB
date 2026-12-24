package com.opensab.domain.call

import com.opensab.domain.audio.NoAudioFocus
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The system is slow to say which notifications are up, on real threads: the session is one, as in the app. */
class ReadingTheShadeTest {

    private val session = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(session.asCoroutineDispatcher())
    private val bus = CallNotificationBus()
    private val done = CopyOnWriteArrayList<String>()

    private val phone = object : PhoneCalls {
        override fun mayActOnCallsOf(packageName: String) = true
        override fun answerRingingCall() = done.add("phone")
        override val mayAct = true
        override val lines = flowOf(null)
        override fun linesNow() = null
        override fun endCall() = false
    }
    private val buttons = object : CallCommands {
        override val answerOpensScreen = true
        override fun answer() = done.add("button")
        override fun reject() = done.add("reject")
        override fun disconnect() = done.add("hang up")
        override fun hasSameHandlesAs(other: CallCommands) = other === this
    }
    private val manager = DefaultCallManager(bus, NoAudioFocus, phone)

    private val asked = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @After
    fun tearDown() {
        release.countDown()
        onSession { manager.stop() }
        scope.cancel()
        session.shutdown()
    }

    private fun onSession(block: () -> Unit) = session.submit(block).get(5, SECONDS)

    private fun post(name: String, time: Long): CallNotificationEvent.Posted = CallNotificationEvent.Posted(
        CallNotification("k", "dialer", "call", "android.app.Notification\$CallStyle", 1, name, name, "tel:600000001", time),
        buttons
    ).also { bus.post(it) }

    private fun ringing(): CallNotificationEvent.Posted {
        onSession { manager.start(scope) }
        return post("Laura", time = 1).also { waitUntil { manager.activeCall.value != null } }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < end) { "Timed out" }
            Thread.sleep(5)
        }
    }

    /** Answers the first reading with [first] once released, and the next ones at once. */
    private fun slowShade(first: CallNotificationEvent.Posted) {
        bus.shade = CallShade {
            if (asked.count > 0) {
                asked.countDown()
                release.await()
            }
            listOf(first)
        }
    }

    private fun press() {
        session.submit { manager.acceptCall(manager.activeCall.value!!) }
        assertTrue(asked.await(5, SECONDS))
    }

    @Test
    fun theSessionGoesOnAndTurningItDownWins() {
        slowShade(ringing())
        press()

        onSession { done += "dash" }
        onSession { manager.rejectCall(manager.activeCall.value!!) }
        release.countDown()
        Thread.sleep(500)
        onSession { }

        assertEquals(listOf("dash", "reject"), done)
        assertEquals(false, manager.activeCall.value?.answerFailed)
    }

    @Test
    fun aReadingThatHangsIsGivenUpAndTheNextPressIsNotHeldByIt() {
        slowShade(ringing())
        press()

        waitUntil { manager.activeCall.value?.answerFailed == true }
        assertEquals(emptyList<String>(), done)

        onSession { manager.acceptCall(manager.activeCall.value!!) }
        waitUntil { done.isNotEmpty() }
        release.countDown()
        Thread.sleep(200)
        assertEquals(listOf("phone"), done)
    }

    @Test
    fun aCallThatEndsWhileItIsReadIsNotAnswered() {
        slowShade(ringing())
        press()

        bus.post(CallNotificationEvent.Removed("k"))
        waitUntil { manager.activeCall.value == null }
        post("Marta", time = 2)
        waitUntil { manager.activeCall.value != null }
        release.countDown()
        Thread.sleep(500)
        onSession { }

        assertEquals(emptyList<String>(), done)
        assertEquals(false, manager.activeCall.value?.answerFailed)
    }
}
