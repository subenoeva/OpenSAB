package com.opensab.domain.audio

import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CueLoudnessTest {

    private fun gain(cue: Cue, loudness: CueLoudness) = loudness.gainOf(CueRecipes.recipeFor(cue))

    private fun raisedDb(cue: Cue, loudness: CueLoudness) =
        20 * log10(gain(cue, loudness) / CueRecipes.recipeFor(cue).gain)

    @Test
    fun `should leave the recipes as they are when soft`() {
        for (cue in Cue.entries) assertEquals(CueRecipes.recipeFor(cue).gain, gain(cue, CueLoudness.SOFT), 0f)
    }

    @Test
    fun `should make every cue louder at each level without clipping`() {
        for (cue in Cue.entries) {
            val gains = CueLoudness.entries.map { gain(cue, it) }
            assertEquals("$cue", gains.distinct().sorted(), gains)
            assertTrue("$cue clips at ${gains.last()}", gains.last() < 1f)
        }
    }

    /** 3 dB is about the least a rider notices as louder, and 6 dB doubles the amplitude. */
    @Test
    fun `should raise the cues of the menus and the volume enough to be noticed`() {
        assertTrue(raisedDb(Cue.MOVE, CueLoudness.NORMAL) >= 4)
        assertTrue(raisedDb(Cue.EDGE, CueLoudness.NORMAL) >= 3)
        assertTrue(raisedDb(Cue.MOVE, CueLoudness.LOUD) >= 7)
        assertTrue(raisedDb(Cue.EDGE, CueLoudness.LOUD) >= 5)
    }

    /** The balance between the cues is by ear: MOVE sounds at every click and the low tones need more. */
    @Test
    fun `should keep the cues in the same order at every level`() {
        val order = Cue.entries.groupBy { CueRecipes.recipeFor(it).gain }.toSortedMap().values.toList()
        for (loudness in CueLoudness.entries) {
            assertEquals("$loudness", order, Cue.entries.groupBy { gain(it, loudness) }.toSortedMap().values.toList())
        }
    }
}
