package com.opensab.domain.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

interface MediaControllerAdapter {

    val musicState: StateFlow<MusicState>

    /** What the player bound since the last [start] says. Null until it has said something, and without one. */
    val livePlayback: StateFlow<LivePlayback?>

    /** No-op by default: an adapter that holds no system resource needs no lifecycle. */
    fun start(scope: CoroutineScope) {}

    fun stop() {}

    fun play()
    fun pause()

    /** The player bound right now, or null without one. It outlives [stop]. */
    fun pauseHandle(): PauseHandle? = null

    fun togglePlayPause()
    fun skipToNext()
    fun skipToPrevious()
    fun volumeUp()
    fun volumeDown()
    fun toggleMute()
    fun reset() {}
}
