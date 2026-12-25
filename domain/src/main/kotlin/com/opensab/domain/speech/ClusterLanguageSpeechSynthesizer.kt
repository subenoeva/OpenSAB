package com.opensab.domain.speech

import java.util.Locale

/**
 * The voice of the cluster, in the [language] its words are written in: Italian read by an English
 * voice is noise. Null is the language of the app. A phrase that asks for a voice of its own gets it.
 */
class ClusterLanguageSpeechSynthesizer(
    private val delegate: SpeechSynthesizer,
    private val language: () -> Locale?
) : SpeechSynthesizer {

    override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean =
        delegate.speak(text, locale ?: language(), onStart)

    override fun stop() = delegate.stop()
}
