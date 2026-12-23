package com.opensab.cluster.text

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class ReadyClusterTextTest {

    /** With a real thread: what is proved is that whoever asks for a word is not the one who waits. */
    @Test(timeout = 10_000)
    fun aSourceThatNeverAnswersHoldsNobodyUp() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val scope = CoroutineScope(Job() + Dispatchers.IO)
        try {
            val words = ReadyClusterText({ asked.countDown(); answer.await(); "late" }, scope)
            assertTrue(asked.await(5, TimeUnit.SECONDS))
            words.refresh()
            for ((token, inEnglish) in ReadyClusterText.IN_ENGLISH) assertEquals(inEnglish, words.resolve(token))
        } finally {
            answer.countDown()
            scope.cancel()
        }
    }

    @Test
    fun aWordThatFailsIsTheOnlyOneInEnglishAndCanBeReadLater() = runTest {
        var broken = true
        val words = ReadyClusterText(
            { if (broken && it == ClusterToken.CRASH_CANCEL) throw java.io.IOException("unreadable") else "[$it]" },
            backgroundScope,
        )
        runCurrent()
        assertEquals("Crash? Cancel", words.resolve(ClusterToken.CRASH_CANCEL))
        assertEquals("[CRASH_SENT]", words.resolve(ClusterToken.CRASH_SENT))

        broken = false
        words.refresh()
        runCurrent()
        assertEquals("[CRASH_CANCEL]", words.resolve(ClusterToken.CRASH_CANCEL))
    }

    @Test
    fun theReserveSaysTheSameAsTheEnglishOfTheRest() {
        for ((token, inEnglish) in ReadyClusterText.IN_ENGLISH) assertEquals(englishClusterText.resolve(token), inEnglish)
    }
}
