package com.opensab.cluster.strip

import com.opensab.domain.settings.MessagePreviewMode.OFF
import com.opensab.domain.settings.MessagePreviewMode.SENDER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleStripChoicesTest {

    private val none = IdleStripChoices()

    @Test
    fun eachChangeIsAnotherVersion() {
        assertEquals(none, none.next(OFF, nowPlaying = false, rideSummary = false))

        val message = none.next(SENDER, nowPlaying = false, rideSummary = false)
        assertEquals(none.copy(message = StripChoice(SENDER, 1)), message)
        val song = message.next(SENDER, nowPlaying = true, rideSummary = false)
        assertEquals(message.copy(nowPlaying = StripChoice(true, 1)), song)
        val ride = song.next(SENDER, nowPlaying = true, rideSummary = true)
        assertEquals(song.copy(rideSummary = StripChoice(true, 1)), ride)
        assertEquals(ride, ride.next(SENDER, nowPlaying = true, rideSummary = true))

        val back = ride.next(OFF, nowPlaying = false, rideSummary = false).next(SENDER, nowPlaying = true, rideSummary = true)
        assertEquals(SENDER, back.message.value)
        assertTrue(back.nowPlaying.value && back.rideSummary.value)
        assertEquals(listOf(3L, 3L, 3L), listOf(back.message, back.nowPlaying, back.rideSummary).map { it.version })
    }
}
