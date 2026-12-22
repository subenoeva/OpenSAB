package com.opensab.app.logging

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber
import java.io.IOException
import java.net.SocketException

/**
 * The tree no longer owns a file, so what is left to prove is what it hands the journal.
 *
 * Every `null` tag is cast because Timber.Tree exposes two other public `log` overloads
 * (message+vararg, throwable+message+vararg) that a bare `null` would resolve to ambiguously.
 */
class FileLoggingTreeTest {

    private val received = mutableListOf<Triple<Char, String, String>>()
    private val tree = FileLoggingTree { p, tag, msg -> received += Triple(p, tag, msg) }

    @Test
    fun aLineReachesTheJournalWithItsPriorityAndTag() {
        tree.log(Log.INFO, "TestTag", "Hello OpenSAB", null)
        assertEquals(listOf(Triple('I', "TestTag", "Hello OpenSAB")), received)
    }

    @Test
    fun anUntaggedLineIsOpenSab() {
        tree.log(Log.DEBUG, null as String?, "x", null)
        assertEquals("OpenSAB", received.single().second)
    }

    private fun throughTimber(call: () -> Unit): String {
        Timber.plant(tree)
        try {
            call()
        } finally {
            Timber.uproot(tree)
        }
        return received.single().third
    }

    /** Any library can quote an address, a name or a token in a message, at any depth of the chain. */
    private fun failure() = IllegalStateException("$QUOTED outer", IOException("$QUOTED cause", SocketException("$QUOTED root")))
        .apply { addSuppressed(IllegalArgumentException("$QUOTED suppressed", ArithmeticException("$QUOTED under it"))) }

    @Test
    fun aFailureIsWrittenAsTheTypesOfItsChainAndNeverItsMessages() {
        val written = throughTimber { Timber.w(failure(), "It failed %d times", 3) }

        assertFalse(written, QUOTED in written)
        assertTrue(written, written.startsWith("It failed 3 times\njava.lang.IllegalStateException\n"))
        listOf(
            "Caused by: java.io.IOException",
            "Caused by: java.net.SocketException",
            "Suppressed: java.lang.IllegalArgumentException",
            "Caused by: java.lang.ArithmeticException"
        ).forEach { link -> assertTrue("$link is missing from $written", link in written) }
    }

    @Test
    fun onlyTheFramesOfOurOwnCodeAreWritten() {
        val written = throughTimber { Timber.w(failure(), "It failed") }

        val frames = written.lines().filter { it.trim().startsWith("at ") }
        assertTrue("our own frames tell where it failed: $written", frames.any { "FileLoggingTreeTest.failure" in it })
        assertEquals(emptyList<String>(), frames.filterNot { it.trim().startsWith("at com.opensab.") })
    }

    @Test
    fun aFailureLoggedWithoutTextIsStillWrittenWithoutItsMessage() {
        val written = throughTimber { Timber.e(failure()) }

        assertFalse(written, QUOTED in written)
        assertTrue(written, written.startsWith("java.lang.IllegalStateException"))
    }

    /** The trace is cut off the text by asking the failure for it again; one that answers differently is withheld. */
    @Test
    fun aFailureThatNeverPrintsTheSameTwiceDoesNotSlipThrough() {
        val restless = object : IOException() {
            private var asked = 0
            override val message: String get() = "$QUOTED ${asked++}"
        }
        val written = throughTimber { Timber.w(restless, "It failed") }

        assertFalse(written, QUOTED in written)
    }

    @Test
    fun aChainThatLoopsEnds() {
        val first = IOException("$QUOTED a")
        val second = IOException("$QUOTED b", first)
        first.initCause(second)

        assertFalse(QUOTED in throughTimber { Timber.w(first, "It failed") })
    }

    @Test
    fun everyPriorityHasItsLetter() {
        listOf(Log.VERBOSE, Log.DEBUG, Log.INFO, Log.WARN, Log.ERROR, Log.ASSERT, 42)
            .forEach { tree.log(it, null as String?, "", null) }
        assertEquals("VDIWEA?", received.joinToString("") { it.first.toString() })
    }

    private companion object {
        const val QUOTED = "https://garage.example/hook?latitude=43.36234"
    }
}
