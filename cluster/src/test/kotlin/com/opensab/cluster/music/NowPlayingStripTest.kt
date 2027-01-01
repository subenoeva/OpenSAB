package com.opensab.cluster.music

import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.RecordingStripBand
import com.opensab.cluster.strip.StripStage
import com.opensab.domain.music.LivePlayback
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.sab.session.projection.PopUpFunction.Companion.IDLE_STRIPS
import com.opensab.sab.session.projection.PopUpFunction.NOW_PLAYING
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingStripTest {

    /** One world for each case, so that several fit in a test. */
    private class Music(private val test: TestScope, on: Boolean = true) {
        val band = RecordingStripBand(NOW_PLAYING)
        val choices = MutableStateFlow(IdleStripChoices().next(MessagePreviewMode.OFF, on, rideSummary = false))
        val playback = MutableStateFlow<LivePlayback?>(null)
        val stage = MutableStateFlow(StripStage(IDLE_STRIPS, turn = 1))
        val strip = NowPlayingStrip(
            choices, playback, stage, MutableStateFlow(VehicleCapabilitiesHolder().state.value), band
        )

        fun start() = also {
            strip.start(test.backgroundScope)
            test.runCurrent()
        }

        /** With A playing for long enough that the next one is news. */
        fun playingA() = start().also {
            play("A")
            pass(10.seconds)
        }

        fun play(
            title: String,
            artist: String = "Artist",
            binding: Long = 1,
            status: PlaybackStatus = PlaybackStatus.PLAYING
        ) {
            playback.value = LivePlayback(binding, TrackMetadata(title, artist), status)
            test.runCurrent()
        }

        fun pass(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }

        /** Runs [change] once the next song has been asked for and before it is shown. */
        fun whileItWaits(change: () -> Unit) {
            test.backgroundScope.launch {
                delay(1.seconds)
                change()
            }
            test.runCurrent()
        }

        fun choose(on: Boolean) = choices.update { it.next(it.message.value, on, it.rideSummary.value) }
    }

    @Test
    fun aNewSongIsShownForFiveSeconds() = runTest {
        val music = Music(this).playingA()
        music.play("B")
        music.pass(999.milliseconds)
        assertEquals(emptyList<String?>(), music.band.asked)
        music.pass(1.milliseconds)
        assertEquals(listOf("Artist · B"), music.band.asked)
        music.pass(4_999.milliseconds)
        assertEquals(listOf("Artist · B"), music.band.asked)
        music.pass(1.milliseconds)
        assertEquals(listOf("Artist · B", null), music.band.asked)

        music.play("C", artist = "")
        music.pass(1.seconds)
        assertEquals("C", music.band.asked.last())
    }

    @Test
    fun theFirstFreshSampleIsNeverNews() = runTest {
        val music = Music(this).start()
        music.pass(5.seconds)
        music.play("B")
        music.pass(5.seconds)
        assertEquals(emptyList<String?>(), music.band.asked)
        music.play("C")
        music.pass(6.seconds)
        assertEquals(listOf("Artist · C"), music.band.shown)

        music.playback.value = null
        runCurrent()
        music.play("D")
        music.pass(5.seconds)
        assertEquals(listOf("Artist · C"), music.band.shown)
    }

    @Test
    fun aSongAlreadyPlayingIsNotAnnounced() = runTest {
        val atOpening = Music(this)
        atOpening.play("A")
        atOpening.start().pass(5.seconds)
        assertEquals("playing already", emptyList<String?>(), atOpening.band.asked)

        val early = Music(this).apply { stage.value = StripStage() }.start()
        early.play("A")
        early.pass(20.seconds)
        early.stage.value = StripStage(IDLE_STRIPS, turn = 1)
        early.pass(2.seconds)
        early.play("B")
        early.pass(5.seconds)
        assertEquals("the music is only settling", emptyList<String?>(), early.band.asked)
        early.play("C")
        early.pass(5.seconds)
        assertEquals(listOf("Artist · C"), early.band.shown)

        val lateArtist = Music(this).start()
        lateArtist.play("A", artist = "")
        lateArtist.pass(5.seconds)
        lateArtist.play("A")
        lateArtist.pass(5.seconds)
        assertEquals("the same song with its artist", emptyList<String?>(), lateArtist.band.asked)
        lateArtist.play("A", artist = "Another")
        lateArtist.pass(5.seconds)
        assertEquals("the artist is not forgotten", listOf("Another · A"), lateArtist.band.shown)
    }

    @Test
    fun anotherPlayerIsNotANewSong() = runTest {
        val music = Music(this).playingA()
        music.play("B", binding = 2)
        music.pass(5.seconds)
        assertEquals(emptyList<String?>(), music.band.asked)
        music.play("C", binding = 2)
        music.pass(5.seconds)
        assertEquals(listOf("Artist · C"), music.band.shown)
        music.play("A", binding = 3)
        music.pass(5.seconds)
        assertEquals("back to the first one", listOf("Artist · C"), music.band.shown)

        val late = Music(this).playingA()
        late.play("", artist = "", binding = 2)
        late.pass(5.seconds)
        late.play("B", binding = 2)
        late.pass(5.seconds)
        assertEquals("its first title came late", emptyList<String?>(), late.band.asked)

        val same = Music(this).playingA()
        same.play("A", binding = 2)
        same.pass(5.seconds)
        assertEquals("the same song in both", emptyList<String?>(), same.band.asked)

        val halfway = Music(this).playingA()
        halfway.play("B")
        halfway.pass(500.milliseconds)
        halfway.play("B", binding = 2)
        halfway.pass(5.seconds)
        assertEquals("while it waited", emptyList<String?>(), halfway.band.asked)
    }

    @Test
    fun volumeAndPauseDoNotTouchIt() = runTest {
        val music = Music(this).playingA()
        music.play("B")
        music.pass(3.seconds)
        music.play("B", status = PlaybackStatus.PAUSED)
        music.playback.update { it?.copy(metadata = it.metadata.copy(album = "Album", durationMs = 1)) }
        music.pass(2_999.milliseconds)
        assertEquals(listOf("Artist · B"), music.band.asked)
        music.pass(1.milliseconds)
        assertEquals(listOf("Artist · B", null), music.band.asked)
    }

    @Test
    fun skippingThroughSongsShowsTheLast() = runTest {
        val music = Music(this).playingA()
        for (title in listOf("B", "C", "D")) {
            music.play(title)
            music.pass(300.milliseconds)
        }
        music.pass(5.seconds)
        assertEquals(listOf("Artist · D"), music.band.shown)
    }

    @Test
    fun aSongThatIsNotPlayingWaits() = runTest {
        val music = Music(this).playingA()
        music.play("B", status = PlaybackStatus.PAUSED)
        music.pass(5.seconds)
        music.play("B", status = PlaybackStatus.NONE)
        music.pass(5.seconds)
        assertEquals(emptyList<String?>(), music.band.asked)
        music.play("B")
        music.pass(1.seconds)
        assertEquals(listOf("Artist · B"), music.band.asked)
    }

    @Test
    fun withoutRoomItIsConsumed() = runTest {
        val music = Music(this).playingA()
        music.play("B")
        music.stage.value = StripStage(IDLE_STRIPS - NOW_PLAYING, turn = 1)
        music.pass(2.seconds)
        music.stage.value = StripStage(IDLE_STRIPS, turn = 1)
        music.pass(5.seconds)
        assertEquals(emptyList<String?>(), music.band.asked)
    }

    @Test
    fun aSongDoesNotCrossToTheNextHold() = runTest {
        val waiting = Music(this).playingA()
        waiting.play("B")
        waiting.pass(500.milliseconds)
        waiting.stage.update { it.copy(turn = 3) }
        waiting.pass(5.seconds)
        assertEquals(emptyList<String?>(), waiting.band.asked)

        val asked = Music(this).playingA()
        asked.play("B")
        asked.whileItWaits { asked.stage.update { it.copy(turn = 3) } }
        asked.pass(5.seconds)
        assertEquals(emptyList<String?>(), asked.band.asked)
    }

    @Test
    fun aTitleWithNothingToReadIsNoSong() = runTest {
        val music = Music(this).playingA()
        music.play(" \u2067\n\u2069 ")
        music.pass(5.seconds)
        music.play("A")
        music.pass(5.seconds)
        assertEquals(emptyList<String?>(), music.band.asked)
    }

    @Test
    fun aSongFromAnotherPlayerIsNotShownLate() = runTest {
        for (next in listOf(LivePlayback(2, TrackMetadata("B", "Artist"), PlaybackStatus.PLAYING), null)) {
            val music = Music(this).playingA()
            music.play("B")
            music.whileItWaits { music.playback.value = next }
            music.pass(5.seconds)
            assertEquals("$next", emptyList<String?>(), music.band.asked)
        }
    }

    @Test
    fun turningItOffDropsTheOneStillWaiting() = runTest {
        val off = Music(this).playingA()
        off.play("B")
        off.whileItWaits { off.choose(false) }
        off.pass(5.seconds)
        assertEquals(emptyList<String?>(), off.band.asked)

        val again = Music(this).playingA()
        again.play("B")
        again.whileItWaits {
            again.choose(false)
            again.choose(true)
        }
        again.pass(5.seconds)
        assertEquals("another choice", emptyList<String?>(), again.band.asked)

        val up = Music(this).playingA()
        up.play("B")
        up.pass(2.seconds)
        up.choose(false)
        runCurrent()
        assertEquals(listOf("Artist · B", null), up.band.asked)
        up.play("C")
        up.pass(5.seconds)
        up.choose(true)
        up.pass(5.seconds)
        assertEquals("what was playing is not news", 1, up.band.shown.size)
        up.play("D")
        up.pass(1.seconds)
        assertEquals("Artist · D", up.band.asked.last())
    }

    @Test
    fun theOtherSettingsDoNotTouchIt() = runTest {
        val music = Music(this).playingA()
        music.play("B")
        music.pass(2.seconds)
        music.choices.update { it.next(MessagePreviewMode.SENDER, nowPlaying = true, rideSummary = true) }
        music.pass(3_999.milliseconds)
        assertEquals(listOf("Artist · B"), music.band.asked)
        music.pass(1.milliseconds)
        assertEquals(listOf("Artist · B", null), music.band.asked)
    }

    @Test
    fun stoppingTakesItDown() = runTest {
        val music = Music(this).playingA()
        music.strip.stop()
        assertEquals(emptyList<String?>(), music.band.asked)
        music.start()
        music.play("B")
        music.pass(5.seconds)
        music.play("C")
        music.pass(2.seconds)
        music.strip.stop()
        assertEquals(listOf("Artist · C", null), music.band.asked)
        music.pass(10.seconds)
        assertEquals(2, music.band.asked.size)
    }
}
