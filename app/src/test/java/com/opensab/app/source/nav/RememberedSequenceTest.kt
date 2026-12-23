package com.opensab.app.source.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class RememberedSequenceTest {

    @Test
    fun eachItemIsWorkedOutOnceAndOnlyWhenReached() {
        val worked = mutableListOf<Int>()
        val remembered = sequenceOf(1, 2, 3).onEach { worked += it }.remembered()

        assertEquals(1, remembered.first())
        assertEquals(2, remembered.first { it == 2 })
        assertEquals(listOf(1, 2), worked)

        assertEquals(listOf(1, 2, 3), remembered.toList())
        assertEquals(listOf(1, 2, 3), remembered.toList())
        assertEquals(listOf(1, 2, 3), worked)
    }
}
