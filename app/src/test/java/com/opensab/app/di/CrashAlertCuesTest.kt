package com.opensab.app.di

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.audio.UnknownCueOutput
import org.junit.Assert.assertEquals
import org.junit.Test

class CrashAlertCuesTest {

    @Test
    fun theAlertSoundsWithSoundCuesOffAndNeverThrows() {
        val player = MockCuePlayer()
        AudioModule.alertCues(player, UnknownCueOutput).play(Cue.FAILURE)
        assertEquals(listOf(Cue.FAILURE), player.played)

        val broken = object : CuePlayer {
            override fun play(cue: Cue): Unit = throw IllegalStateException("Track released")
        }
        AudioModule.alertCues(broken, UnknownCueOutput).play(Cue.FAILURE)
    }
}
