package com.opensab.cluster.safety

import com.opensab.logging.Log
import com.opensab.logging.LogSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenewedWakeLockTest {

    private fun warningsOf(lock: (hold: (Long) -> AutoCloseable?) -> RenewedWakeLock): List<String> {
        val lines = mutableListOf<String>()
        val sink = LogSink { _, _, message, args -> lines += String.format(message.orEmpty(), *args) }
        var broken = false
        val renewed = lock { if (broken) error("no lock") else AutoCloseable { error("not held") } }
        Log.install(sink)
        try {
            renewed.renew()
            broken = true
            renewed.renew()
            renewed.release()
        } finally {
            Log.uninstall(sink)
        }
        assertEquals(2, lines.size)
        return lines
    }

    @Test
    fun itSaysWhatItWasFor() {
        val named = warningsOf { RenewedWakeLock(1_000, { 0 }, it, purpose = "the session") }
        val byDefault = warningsOf { RenewedWakeLock(1_000, { 0 }, it) }

        assertTrue("got $named", named.all { "the session" in it })
        assertTrue("got $byDefault", byDefault.all { "crash detection" in it })
    }
}
