package com.opensab.app.source.music

import com.opensab.domain.music.BoundSession
import com.opensab.domain.music.MediaSessionSnapshot
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Players are chosen and heard on any thread, and the last one chosen is the one that has to stay. */
class SessionBindingTest {

    private val changes = Collections.synchronizedList(mutableListOf<Pair<String?, String?>>())
    private val failures = Collections.synchronizedList(mutableListOf<Throwable>())

    @Volatile
    private var onRead: (String) -> Unit = {}

    @Volatile
    private var onChange: (String?) -> Unit = {}

    @Volatile
    private var onFailure: () -> Unit = {}

    private val binding = SessionBinding<String>(
        isSame = { bound, next -> bound == next },
        onChange = { old, new ->
            changes += old to new
            onChange(new)
        },
        read = {
            onRead(it)
            snapshot(it)
        },
        onFailure = {
            failures += it
            onFailure()
        }
    )

    private fun snapshot(player: String) = MediaSessionSnapshot(player, TrackMetadata("Song of $player"), PlaybackStatus.PLAYING)

    private fun assertBound(player: String, number: Long) {
        assertEquals(player, binding.current)
        assertEquals(snapshot(player), binding.activeSession.value)
        assertEquals(BoundSession(number, snapshot(player)), binding.boundSession.value)
    }

    private fun assertNothingBound() {
        assertNull(binding.current)
        assertNull(binding.activeSession.value)
        assertNull(binding.boundSession.value)
    }

    /** Where one thread stops until the test lets it go on. Only the first one to arrive does. */
    private inner class Stop {
        private val reached = CountDownLatch(1)
        private val open = CountDownLatch(1)

        init {
            stops += this
        }

        fun hold() {
            if (reached.count == 0L) return
            reached.countDown()
            open.await(WAIT, TimeUnit.SECONDS)
        }

        fun await() = assertTrue(reached.await(WAIT, TimeUnit.SECONDS))
        fun release() = open.countDown()
    }

    private val stops = mutableListOf<Stop>()
    private val threads = mutableListOf<Thread>()

    private fun run(block: () -> Unit): Thread = thread(isDaemon = true, block = block).also { threads += it }

    private fun Thread.assertEnds() {
        join(WAIT * 1_000)
        assertFalse(isAlive)
    }

    @After
    fun letGo() {
        stops.forEach { it.release() }
        threads.forEach { it.join(1_000) }
    }

    @Test
    fun aLateReadingDoesNotOutliveTheNextSession() {
        binding.bind { "A" }
        val stop = Stop()
        onRead = { if (it == "A") stop.hold() }
        val late = run { binding.publish() }
        stop.await()

        val next = run { binding.bind { "B" } }
        next.join(200)
        assertTrue("it waits for the reading", next.isAlive)
        stop.release()
        late.assertEnds()
        next.assertEnds()

        assertBound("B", 2)
    }

    @Test
    fun theLastChoiceWins() {
        var preferred = "A"
        val stop = Stop()
        val first = run {
            binding.bind {
                val choice = preferred
                stop.hold()
                choice
            }
        }
        stop.await()
        preferred = "B"
        val isChoosing = CountDownLatch(1)
        val second = run {
            binding.bind {
                isChoosing.countDown()
                preferred
            }
        }
        assertFalse("one choice at a time", isChoosing.await(200, TimeUnit.MILLISECONDS))
        stop.release()
        first.assertEnds()
        second.assertEnds()

        assertBound("B", 2)
    }

    @Test
    fun theNumberOnlyGrowsWithAnotherSession() {
        val numbers = listOf("A", "A", "B", null, "A").map { player ->
            binding.bind { player }
            binding.publish()
            binding.boundSession.value?.binding
        }
        assertEquals(listOf(1L, 1L, 2L, null, 4L), numbers)
        assertEquals(listOf(null to "A", "A" to "B", "B" to null, null to "A"), changes)
    }

    @Test
    fun aFailureDoesNotUndoTheNextSession() {
        binding.bind { "A" }
        assertTheNextOneStays(number = 3) { binding.bind { error("no access") } }

        onRead = { if (it == "C") error("dead") }
        // Binding nothing counts as well: C is 4 and nothing is 5.
        assertTheNextOneStays(number = 6) { binding.bind { "C" } }
        onRead = {}
        onChange = { if (it == "D") error("dead") }
        assertTheNextOneStays(number = 9) { binding.bind { "D" } }
        assertEquals(3, failures.size)
    }

    /** [fail] stops halfway through its failure, and B comes in meanwhile. */
    private fun assertTheNextOneStays(number: Long, fail: () -> Unit) {
        val stop = Stop()
        onFailure = stop::hold
        val failing = run(fail)
        stop.await()
        val isChoosing = CountDownLatch(1)
        val next = run {
            binding.bind {
                isChoosing.countDown()
                "B"
            }
        }
        assertFalse("the failure is settled first", isChoosing.await(200, TimeUnit.MILLISECONDS))
        stop.release()
        failing.assertEnds()
        next.assertEnds()
        assertBound("B", number)
    }

    @Test
    fun aFailureLeavesNothingBound() {
        binding.bind { "A" }
        changes.clear()
        binding.bind { error("no access") }

        assertNothingBound()
        assertEquals(listOf("A" to null), changes)
        assertEquals(1, failures.size)
    }

    private companion object {
        const val WAIT = 5L
    }
}
