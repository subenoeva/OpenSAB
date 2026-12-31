package com.opensab.domain.music

/** One player, and no other, that can still be paused and resumed after the session has let go of it. */
interface PauseHandle {
    fun isPlaying(): Boolean
    fun pause()
    fun resume()
}
