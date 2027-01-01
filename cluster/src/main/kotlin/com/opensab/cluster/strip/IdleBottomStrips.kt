package com.opensab.cluster.strip

import com.opensab.cluster.message.MessagePreviewStrip
import com.opensab.cluster.music.NowPlayingStrip
import com.opensab.cluster.ride.RideSummaryStrip
import kotlinx.coroutines.CoroutineScope

/** What fills the bottom of the cluster when nothing more urgent does. Each one only says what it wants seen. */
class IdleBottomStrips(
    private val message: MessagePreviewStrip,
    private val nowPlaying: NowPlayingStrip,
    private val rideSummary: RideSummaryStrip
) {
    fun start(scope: CoroutineScope) {
        message.start(scope)
        nowPlaying.start(scope)
        rideSummary.start(scope)
    }

    /** Takes down whatever is up. Only the messages already seen are remembered for the next session. */
    fun stop() {
        rideSummary.stop()
        nowPlaying.stop()
        message.stop()
    }
}
