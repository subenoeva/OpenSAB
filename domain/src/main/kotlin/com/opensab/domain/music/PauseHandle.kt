package com.opensab.domain.music

/** A player that can still be paused after the session has let go of it. */
interface PauseHandle {
    fun isPlaying(): Boolean
    fun pause()
}
