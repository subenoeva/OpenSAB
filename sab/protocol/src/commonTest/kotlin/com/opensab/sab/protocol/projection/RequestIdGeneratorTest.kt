package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertEquals

class RequestIdGeneratorTest {

    @Test
    fun generatesMonotonicIncrementingIds() {
        val generator = RequestIdGenerator()
        val id1 = generator.nextId()
        val id2 = generator.nextId()
        val id3 = generator.nextId()

        assertEquals(1, id1)
        assertEquals(2, id2)
        assertEquals(3, id3)
    }

    @Test
    fun wrapsAroundAtMaxByteValue() {
        val generator = RequestIdGenerator(initialValue = 254)
        assertEquals(254, generator.nextId())
        assertEquals(255, generator.nextId())
        assertEquals(1, generator.nextId()) // Wraps to 1
    }

    @Test
    fun preservesInitialValueAndResetBehavior() {
        val generator = RequestIdGenerator(initialValue = 256)
        assertEquals(256, generator.nextId())
        assertEquals(1, generator.nextId())
        generator.reset()
        assertEquals(1, generator.nextId())
    }
}
