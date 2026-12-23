package com.opensab.app.source.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsSimTest {

    @Test
    fun `a SIM fixed for SMS is left to Android`() {
        assertNull(Sims(sms = 1, calls = 2, data = 2, inUse = listOf(1, 2)).simToName())
    }

    @Test
    fun `with none for SMS it is the one for calls, then the one for data, then any in use`() {
        assertEquals(2, Sims(calls = 2, data = 3, inUse = listOf(1, 2, 3)).simToName())
        assertEquals(3, Sims(data = 3, inUse = listOf(1, 2, 3)).simToName())
        assertEquals(1, Sims(inUse = listOf(1, 2, 3)).simToName())
    }

    @Test
    fun `a SIM that was taken out does not count, whatever it was fixed for`() {
        assertEquals(5, Sims(sms = 1, calls = 2, data = 5, inUse = listOf(4, 5)).simToName())
        assertEquals(4, Sims(sms = 1, calls = 2, data = 3, inUse = listOf(4)).simToName())
    }

    @Test
    fun `a query Android refuses passes on to the next`() {
        val refuses = { throw SecurityException("no permission") }
        assertEquals(2, Sims(onSms = refuses, calls = 2, inUse = listOf(1, 2)).simToName())
        assertEquals(3, Sims(onCalls = { throw UnsupportedOperationException() }, data = 3, inUse = listOf(1, 3)).simToName())
        assertEquals(1, Sims(onData = refuses, inUse = listOf(1, 2)).simToName())
        assertNull(Sims(onInUse = refuses).simToName())
    }

    @Test
    fun `a SIM whose state cannot be read is taken at its word`() {
        assertNull(Sims(sms = 1, calls = 2, onIsInUse = { throw SecurityException() }).simToName())
        assertEquals(2, Sims(calls = 2, onIsInUse = { throw SecurityException() }).simToName())
    }

    @Test
    fun `with no SIM at all it is left to Android`() {
        assertNull(Sims().simToName())
    }

    @Test
    fun `it is read again each time, so a retry follows a change of SIM`() {
        val sims = Sims(calls = 2, inUse = listOf(1, 2))
        assertEquals(2, sims.simToName())
        sims.inUse = listOf(1)
        assertEquals(1, sims.simToName())
    }

    private class Sims(
        sms: Int = -1,
        calls: Int = -1,
        data: Int = -1,
        var inUse: List<Int> = emptyList(),
        private val onSms: () -> Int = { sms },
        private val onCalls: () -> Int = { calls },
        private val onData: () -> Int = { data },
        private val onInUse: (() -> List<Int>)? = null,
        private val onIsInUse: ((Int) -> Boolean)? = null,
    ) : SimQueries {
        override fun forSms() = onSms()
        override fun forCalls() = onCalls()
        override fun forData() = onData()
        override fun inUse() = onInUse?.invoke() ?: inUse
        override fun isInUse(id: Int) = onIsInUse?.invoke(id) ?: (id in inUse)
    }
}
