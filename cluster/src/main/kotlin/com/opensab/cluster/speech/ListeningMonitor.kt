package com.opensab.cluster.speech

import com.opensab.domain.speech.SpeechRecognizer
import com.opensab.sab.protocol.projection.ActiveIndicator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** What the rider is being listened to for, and the bit of the status bar that stands for it. */
enum class ListeningTarget(val indicator: ActiveIndicator) {
    PHONE(ActiveIndicator.PHONE),
    MESSAGE(ActiveIndicator.MESSAGE),
    NAVIGATION(ActiveIndicator.NAVIGATION)
}

/**
 * Knows when the microphone is open and what for, which the pages that listen say nowhere else. Each of
 * them is handed its recognizer through [watch].
 */
class ListeningMonitor {

    private val lock = Any()

    /** The listen under way. An object of its own: two of them may be for the same thing. */
    private var current: Any? = null

    private val _target = MutableStateFlow<ListeningTarget?>(null)

    /** What the open microphone is for, or null while it is closed. */
    val target: StateFlow<ListeningTarget?> = _target.asStateFlow()

    fun watch(recognizer: SpeechRecognizer, target: ListeningTarget): SpeechRecognizer = object : SpeechRecognizer {
        override suspend fun listen(locale: Locale?): String? {
            val listen = Any()
            begin(listen, target)
            try {
                return recognizer.listen(locale)
            } finally {
                end(listen)
            }
        }
    }

    private fun begin(listen: Any, target: ListeningTarget) = synchronized(lock) {
        current = listen
        _target.value = target
    }

    /** A page takes its time to close the microphone, and the next one may be listening already. */
    private fun end(listen: Any) = synchronized(lock) {
        if (current === listen) {
            current = null
            _target.value = null
        }
    }
}
