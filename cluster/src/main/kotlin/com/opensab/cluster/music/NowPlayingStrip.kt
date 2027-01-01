package com.opensab.cluster.music

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.StripOrder
import com.opensab.cluster.strip.StripStage
import com.opensab.cluster.strip.TransientStrip
import com.opensab.cluster.strip.cutTo
import com.opensab.cluster.strip.forTheStrip
import com.opensab.cluster.text.TextBudget
import com.opensab.domain.music.LivePlayback
import com.opensab.domain.music.PlaybackStatus
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Each new song, for a moment. Only a change between two songs of the same player is one: what was already
 * playing when the session opened, or in the player that has just come to the front, is not news.
 *
 * Finding the song and showing it go apart. Together, turning the volume up or pausing would cut the wait
 * that takes the strip down.
 */
class NowPlayingStrip(
    private val choices: StateFlow<IdleStripChoices>,
    private val playback: StateFlow<LivePlayback?>,
    private val stage: StateFlow<StripStage>,
    capabilities: StateFlow<VehicleCapabilities>,
    band: PopUpBand
) {
    private val strip = TransientStrip(
        PopUpFunction.NOW_PLAYING, band, stage, capabilities,
        choice = { choices.value.nowPlaying.version },
        binding = { playback.value?.binding }
    )
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job != null) return
        // Of this session: an order left from the one before is for nobody.
        val orders = Channel<StripOrder?>(Channel.CONFLATED)
        job = scope.launch {
            launch { orders.receiveAsFlow().collectLatest { if (it == null) strip.drop() else strip.show(it, SHOWN_FOR) } }
            choices.map { it.nowPlaying }.distinctUntilChanged().collectLatest { choice ->
                orders.trySend(null)
                if (choice.value) watch(orders)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        strip.drop()
    }

    private data class Song(val title: String, val artist: String) {
        /** The artist often comes after the title. */
        fun isSame(other: Song): Boolean =
            title == other.title && (artist == other.artist || artist.isEmpty() || other.artist.isEmpty())

        fun text(): String = (if (artist.isEmpty()) title else "$artist · $title").cutTo(TextBudget.POPUP)
    }

    /** What matters of a [LivePlayback]: not the volume, nor the album, nor how long it is. */
    private data class Sample(val binding: Long, val song: Song, val isPlaying: Boolean)

    private fun sampleOf(live: LivePlayback) = Sample(
        live.binding,
        // Cleaned before anything is decided: a title of blanks is no title.
        Song(live.metadata.title.forTheStrip(), live.metadata.artist.forTheStrip()),
        live.status == PlaybackStatus.PLAYING
    )

    private suspend fun watch(orders: SendChannel<StripOrder?>): Unit = coroutineScope {
        /** The last song that is not to be announced, and the player it comes from. */
        var known: Song? = null
        var knownBinding: Long? = null
        var isSettled = false
        launch {
            stage.first { PopUpFunction.NOW_PLAYING in it.room }
            delay(SETTLES_IN)
            isSettled = true
        }
        playback.map { it?.let(::sampleOf) }.distinctUntilChanged().collectLatest { sample ->
            if (sample?.binding != knownBinding) {
                known = null
                knownBinding = sample?.binding
            }
            if (sample == null || sample.song.title.isEmpty()) return@collectLatest
            val song = sample.song
            val last = known
            when {
                last == null || !isSettled -> known = song
                song.isSame(last) -> if (last.artist.isEmpty()) known = song
                sample.isPlaying -> {
                    // Songs skipped one after the other say nothing, and the artist has time to come.
                    val asked = strip.seal()
                    delay(PLAYS_FOR)
                    known = song
                    if (asked != null && asked.binding == sample.binding && asked == strip.seal()) {
                        orders.trySend(StripOrder(LiveScreenPresets.nowPlayingStrip(song.text()), asked))
                    }
                }
            }
        }
    }

    private companion object {
        val SHOWN_FOR = 5.seconds
        val PLAYS_FOR = 1.seconds

        /** After the first time there is room, while the music of before the session comes back. */
        val SETTLES_IN = 3.seconds
    }
}
