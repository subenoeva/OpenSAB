package com.opensab.domain.speech

import java.util.Locale

/**
 * The voice of the pages, which has nothing to say while [isTaken]: the engine says one phrase at a
 * time whoever asks for it, so a page would make a crash alert wait. A phrase that is not said is not
 * kept for later.
 */
class YieldingSpeechSynthesizer(
    private val delegate: SpeechSynthesizer,
    private val isTaken: () -> Boolean
) : SpeechSynthesizer {

    override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean =
        !isTaken() && delegate.speak(text, locale, onStart)

    override fun stop() = delegate.stop()
}
