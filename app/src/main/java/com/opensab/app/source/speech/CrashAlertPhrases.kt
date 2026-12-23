package com.opensab.app.source.speech

import android.content.Context
import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.cluster.safety.CrashPhrase

/** The words of [phrase] in the language of the app. */
internal fun Context.crashAlertText(phrase: CrashPhrase): String = when (phrase) {
    is CrashPhrase.SecondsLeft -> getString(phrase.string(), phrase.seconds)
    is CrashPhrase.Started -> {
        val text = getString(phrase.string())
        if (phrase.isSimulation) "${getString(R.string.speech_crash_test)} $text" else text
    }
    else -> getString(phrase.string())
}

@StringRes
internal fun CrashPhrase.string(): Int = when (this) {
    is CrashPhrase.Started -> if (handlebarHeard) R.string.speech_crash_started else R.string.speech_crash_started_phone
    is CrashPhrase.SecondsLeft -> R.string.speech_crash_seconds
    CrashPhrase.Cancelled -> R.string.speech_crash_cancelled
    CrashPhrase.TestOver -> R.string.speech_crash_test_over
    CrashPhrase.Sent -> R.string.speech_crash_sent
    CrashPhrase.NotSent -> R.string.speech_crash_not_sent
    CrashPhrase.WillRetry -> R.string.speech_crash_retrying
    CrashPhrase.Unconfirmed -> R.string.speech_crash_unconfirmed
}
