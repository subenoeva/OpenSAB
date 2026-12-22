package com.opensab.app.source.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class UtteranceSignalsTest {

    private val events = mutableListOf<String>()
    private val signals = UtteranceSignals("mine", { events += "start" }, { whole -> events += "end whole=$whole" })

    @Test
    fun aPhraseStartsAndEndsOnce() {
        repeat(2) { signals.started("mine") }
        signals.ended("mine", whole = true)
        signals.ended("mine", whole = false)

        assertEquals(listOf("start", "end whole=true"), events)
    }

    @Test
    fun aStartAfterTheEndIsIgnored() {
        signals.ended("mine", whole = false)
        repeat(2) { signals.started("mine") }

        assertEquals(listOf("end whole=false"), events)
    }

    @Test
    fun theSignalsOfAnotherPhraseAreIgnored() {
        for (id in listOf("other", null)) {
            signals.started(id)
            signals.ended(id, whole = true)
        }

        assertEquals(emptyList<String>(), events)
    }
}
