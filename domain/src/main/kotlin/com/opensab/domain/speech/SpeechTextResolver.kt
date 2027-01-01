package com.opensab.domain.speech

import java.util.Locale

/**
 * Turns a named phrase into the words the rider hears.
 *
 * It exists because `com.opensab.cluster` sees neither Android nor `R`, and speaking needs a
 * localized string. So the engine says *which* phrase with a [SpeechRequest] and something below
 * the seam says it in a language: the implementation is the only thing in the engine's path that
 * sees `R`, and the table it reads is the only file of this package that names it
 * (`SpeechPhrases` (`:app`)). Everything above this line stays testable on the JVM.
 *
 * A `fun interface` because there is one question to answer and no state to keep: a page under
 * test hands over a lambda, and only the app hands over the resource-backed implementation.
 */
fun interface SpeechTextResolver {

    /** The essential part, in the rider's language, with [SpeechRequest.args] already substituted. */
    fun resolve(request: SpeechRequest): String

    /**
     * What the buttons do here, or null when the phrase has nothing to add. Apart from [resolve]
     * because the two have different lives: a press cuts the help and not the information, and the
     * help is always in the rider's language even when [SpeechRequest.locale] is not.
     */
    fun help(request: SpeechRequest): String? = null

    /** The language its words are in. Null is the default of the system. */
    val locale: Locale? get() = null

    /** This one with its language fixed: whatever changes later, its words and its [locale] still match. */
    fun now(): SpeechTextResolver = this
}
