package com.opensab.cluster.speech

import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.domain.speech.RecognitionFailure
import com.opensab.domain.speech.SpeechRecognitionException
import com.opensab.domain.speech.SpeechRecognizer
import com.opensab.sab.protocol.projection.ActiveIndicator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ListeningMonitorTest {

    private val monitor = ListeningMonitor()
    private val recognizer = MockSpeechRecognizer()

    @Test
    fun theTargetIsSetOnlyWhileListening() = runTest {
        recognizer.listensUntilReleased = true
        val watched = monitor.watch(recognizer, ListeningTarget.PHONE)
        assertNull(monitor.target.value)

        val heard = async { watched.listen(Locale.ITALIAN) }
        runCurrent()
        assertEquals(ListeningTarget.PHONE, monitor.target.value)
        assertEquals(Locale.ITALIAN, recognizer.lastLocale)

        recognizer.release("Ana")
        assertEquals("Ana", heard.await())
        assertNull(monitor.target.value)
    }

    @Test
    fun itIsClearedWhenListeningFailsOrIsCancelled() = runTest {
        val watched = monitor.watch(recognizer, ListeningTarget.MESSAGE)
        recognizer.willFail(RecognitionFailure.entries.first())
        val failure = runCatching { watched.listen() }.exceptionOrNull()
        assertTrue("$failure", failure is SpeechRecognitionException)
        assertNull(monitor.target.value)

        recognizer.listensUntilReleased = true
        val listening = launch { watched.listen() }
        runCurrent()
        assertEquals(ListeningTarget.MESSAGE, monitor.target.value)
        listening.cancel()
        listening.join()
        assertTrue(listening.isCancelled)
        assertNull(monitor.target.value)
    }

    /** Leaving a page for another that listens too: the first microphone takes its time to close. */
    @Test
    fun aNewListenIsNotClearedByTheEndOfTheOldOne() = runTest {
        val closed = CompletableDeferred<Unit>()
        val slowToClose = object : SpeechRecognizer {
            override suspend fun listen(locale: Locale?): String? = try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { closed.await() }
            }
        }
        val old = launch { monitor.watch(slowToClose, ListeningTarget.MESSAGE).listen() }
        runCurrent()
        old.cancel()
        runCurrent()

        // The same target too: it is the listen that is told apart, not what it is for.
        recognizer.listensUntilReleased = true
        val new = launch { monitor.watch(recognizer, ListeningTarget.MESSAGE).listen() }
        runCurrent()
        closed.complete(Unit)
        old.join()

        assertEquals(ListeningTarget.MESSAGE, monitor.target.value)
        recognizer.release()
        new.join()
        assertNull(monitor.target.value)
    }

    @Test
    fun eachTargetHasTheIndicatorOfWhatItIsFor() {
        assertEquals(
            listOf(ActiveIndicator.PHONE, ActiveIndicator.MESSAGE, ActiveIndicator.NAVIGATION),
            ListeningTarget.entries.map { it.indicator }
        )
    }
}
