package com.opensab.cluster

import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import java.util.Locale

/**
 * Words with their language in front, `de:MUSIC_LOADING`, and the help with a `?` before it. What
 * [now] gives stays in the language it was asked in.
 */
class SwitchableSpeech(var language: Locale?) : SpeechTextResolver {

    /** Runs once each text is worked out: the moment a language can change before the voice has it. */
    var onResolve: () -> Unit = {}

    override val locale: Locale? get() = language

    override fun resolve(request: SpeechRequest): String = resolve(request, language)

    override fun help(request: SpeechRequest): String? = help(request, language)

    override fun now(): SpeechTextResolver {
        val fixed = language
        return object : SpeechTextResolver {
            override val locale: Locale? = fixed
            override fun resolve(request: SpeechRequest): String = resolve(request, fixed)
            override fun help(request: SpeechRequest): String? = help(request, fixed)
        }
    }

    private fun resolve(request: SpeechRequest, language: Locale?): String =
        (if (request.token == SpeechToken.HELP_ONLY) "" else "${tag(language)}:${request.token}").also { onResolve() }

    private fun help(request: SpeechRequest, language: Locale?): String =
        "?${tag(language)}:${request.help ?: request.token}".also { onResolve() }

    private fun tag(language: Locale?) = language?.language ?: "-"
}
