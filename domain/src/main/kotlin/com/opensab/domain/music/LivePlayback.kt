package com.opensab.domain.music

/** What a player says, as it came. Two with another [binding] are not one song after the other. */
data class LivePlayback(val binding: Long, val metadata: TrackMetadata, val status: PlaybackStatus)
