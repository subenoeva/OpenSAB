package com.opensab.cluster.strip

import com.opensab.cluster.message.MessagePreviewStrip
import com.opensab.cluster.music.NowPlayingStrip
import com.opensab.cluster.ride.RecordingRideController
import com.opensab.cluster.ride.RideSummaryStrip
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.music.LivePlayback
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class IdleBottomStripsTest {

    private val messages = RecordingStripBand(PopUpFunction.MESSAGE_PREVIEW)
    private val songs = RecordingStripBand(PopUpFunction.NOW_PLAYING)
    private val rides = RecordingStripBand(PopUpFunction.RIDE_SUMMARY)

    private val choices = MutableStateFlow(
        IdleStripChoices().next(MessagePreviewMode.SENDER_AND_TEXT, nowPlaying = true, rideSummary = true)
    )
    private val message = MutableStateFlow<MessageInfo?>(null)
    private val playback = MutableStateFlow<LivePlayback?>(null)
    private val controller = RecordingRideController()
    private val stage = MutableStateFlow(StripStage(PopUpFunction.IDLE_STRIPS, turn = 1))
    private val capabilities = MutableStateFlow(VehicleCapabilitiesHolder().state.value)

    private val strips = IdleBottomStrips(
        MessagePreviewStrip(choices, message, stage, capabilities, messages, englishClusterText),
        NowPlayingStrip(choices, playback, stage, capabilities, songs),
        RideSummaryStrip(
            choices, controller, MutableStateFlow(RideSettings()), stage, capabilities, rides,
            englishClusterText, englishRideFigures, MutableStateFlow(null)
        ) { 0L }
    )

    private fun TestScope.pass(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    private fun play(title: String) {
        playback.value = LivePlayback(1, TrackMetadata(title), PlaybackStatus.PLAYING)
    }

    @Test
    fun aSecondSessionStartsClean() = runTest {
        strips.start(backgroundScope)
        runCurrent()
        play("A")
        controller.live.value = LiveRide("a", startMillis = 0, distanceMeters = 400.0, status = LiveRideStatus.RECORDING)
        pass(5.seconds)
        play("B")
        pass(1.seconds)
        message.value = MessageInfo("Ana", "Hi", timestamp = 1)
        runCurrent()
        assertEquals(listOf(listOf("Ana: Hi"), listOf("B"), listOf("0.4 km · 0:00")), listOf(messages, songs, rides).map { it.asked })

        strips.stop()
        for (band in listOf(messages, songs, rides)) assertEquals(listOf(null), band.asked.drop(1))
        pass(20.seconds)
        for (band in listOf(messages, songs, rides)) assertEquals(2, band.asked.size)

        strips.start(backgroundScope)
        pass(20.seconds)
        for (band in listOf(messages, songs)) assertEquals("nothing from before", 1, band.shown.size)
        message.value = MessageInfo("Ana", "Hello?", timestamp = 2)
        play("C")
        pass(1.seconds)
        assertEquals("Ana: Hello?", messages.asked.last())
        assertEquals("C", songs.asked.last())
    }

    @Test
    fun startingTwiceWatchesOnce() = runTest {
        strips.start(backgroundScope)
        strips.start(backgroundScope)
        runCurrent()
        message.value = MessageInfo("Ana", "Hi", timestamp = 1)
        runCurrent()
        assertEquals(1, messages.shown.size)
        strips.stop()
        message.value = MessageInfo("Leo", "Hi", timestamp = 1)
        pass(1.seconds)
        assertEquals("and nobody is left watching", 1, messages.shown.size)
    }
}
