package com.opensab.app.source.speech

/**
 * What the engine says about one phrase, told at most once each and in order.
 *
 * The listener belongs to the engine and not to the phrase, and engines are not careful: a callback
 * about the phrase `QUEUE_FLUSH` just cut can still land here, and so can a start that comes twice or
 * after the end. Callbacks may arrive on any thread.
 */
internal class UtteranceSignals(
    private val id: String,
    private val onStart: () -> Unit,
    private val onEnd: (whole: Boolean) -> Unit
) {
    private var started = false
    private var ended = false

    @Synchronized
    fun started(id: String?) {
        if (id != this.id || started || ended) return
        started = true
        onStart()
    }

    /** @param whole false when the engine refused the phrase, cut it or failed. */
    @Synchronized
    fun ended(id: String?, whole: Boolean) {
        if (id != this.id || ended) return
        ended = true
        onEnd(whole)
    }
}
