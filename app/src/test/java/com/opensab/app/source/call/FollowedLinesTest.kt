package com.opensab.app.source.call

import com.opensab.domain.call.LineState
import com.opensab.domain.call.LineState.IDLE
import com.opensab.domain.call.LineState.RINGING
import com.opensab.domain.call.PhoneLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowedLinesTest {

    private val listening = mutableMapOf<Int?, (LineState) -> Unit>()
    private val stuck = mutableSetOf<Int?>()
    private val told = mutableListOf<PhoneLines?>()

    private val lines = FollowedLines(
        follow = { sim, onState ->
            listening[sim] = onState
            {
                if (sim in stuck) throw IllegalStateException("cannot be let go")
                listening -= sim
            }
        },
        tell = { told += it }
    )

    private fun says(sim: Int?, state: LineState) = listening.getValue(sim)(state)

    @Test
    fun `nothing is told until every line has spoken`() {
        lines.start()
        says(null, IDLE)
        lines.onSims(setOf(3, 7))
        says(3, IDLE)
        assertEquals(emptyList<PhoneLines?>(), told)

        says(7, IDLE)
        says(7, RINGING)

        assertEquals(listOf(PhoneLines(IDLE, mapOf(3 to IDLE, 7 to IDLE)), PhoneLines(IDLE, mapOf(3 to IDLE, 7 to RINGING))), told)
    }

    @Test
    fun `a SIM that is taken out is let go and says nothing more`() {
        lines.start()
        lines.onSims(setOf(3, 7))
        listOf(null, 3, 7).forEach { says(it, IDLE) }
        val late = listening.getValue(3)
        told.clear()

        lines.onSims(setOf(7))
        late(RINGING)

        assertEquals(setOf(null, 7), listening.keys)
        assertEquals(listOf<PhoneLines?>(PhoneLines(IDLE, mapOf(7 to IDLE))), told)
        lines.onSims(emptySet())
        assertEquals("with no SIM nobody tells", null, told.last())
    }

    @Test
    fun `stopping lets all of them go, even if one cannot be`() {
        lines.start()
        lines.onSims(setOf(3, 7))
        listOf(null, 3, 7).forEach { says(it, IDLE) }
        val late = listening.values.toList()
        told.clear()
        stuck += 3

        lines.stop()
        late.forEach { it(RINGING) }

        assertEquals(setOf<Int?>(3), listening.keys)
        assertTrue(told.isEmpty())
    }
}
