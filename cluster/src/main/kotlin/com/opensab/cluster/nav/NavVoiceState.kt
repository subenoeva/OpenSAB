package com.opensab.cluster.nav

import com.opensab.domain.nav.GuidanceBlock
import com.opensab.domain.speech.RecognitionFailure

internal sealed interface NavVoiceState {
    data object Listening : NavVoiceState
    data class Confirming(val query: String) : NavVoiceState {
        override fun toString(): String = "Confirming(queryChars=${query.length})"
    }
    data class Launching(val query: String) : NavVoiceState {
        override fun toString(): String = "Launching(queryChars=${query.length})"
    }
    data object NothingUnderstood : NavVoiceState
    data class Failed(val reason: RecognitionFailure) : NavVoiceState
    data object NoAppAvailable : NavVoiceState
    data class AmbiguousQuery(val query: String) : NavVoiceState {
        override fun toString(): String = "AmbiguousQuery(queryChars=${query.length})"
    }
    data class UnlockPhone(val query: String) : NavVoiceState {
        override fun toString(): String = "UnlockPhone(queryChars=${query.length})"
    }
    data class GuidanceBlocked(val block: GuidanceBlock) : NavVoiceState
}
