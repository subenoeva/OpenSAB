package com.opensab.app.logging

import android.util.Log
import com.opensab.logging.FailureTrace
import com.opensab.logging.journal.JournalSink
import timber.log.Timber

/**
 * Hands each Timber line to the session journal, which owns every file. Every failure reaches the
 * journal through here, logged by the facade or straight through Timber, so this is where its
 * messages are left out: Timber has already appended the whole stack trace to message, and it is
 * replaced by its [FailureTrace].
 */
class FileLoggingTree(private val sink: JournalSink) : Timber.Tree() {

    public override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        sink.append(letterOf(priority), tag ?: "OpenSAB", if (t == null) message else withoutMessages(message, t))
    }

    private fun withoutMessages(message: String, t: Throwable): String {
        val appended = t.stackTraceToString()
        val text = when {
            message == appended -> ""
            message.endsWith("\n$appended") -> message.removeSuffix("\n$appended")
            // A failure that prints differently each time: where the text ends is unknown, so none is kept.
            else -> "[text withheld]"
        }
        return listOf(text, FailureTrace.of(t)).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun letterOf(priority: Int) = when (priority) {
        Log.VERBOSE -> 'V'
        Log.DEBUG -> 'D'
        Log.INFO -> 'I'
        Log.WARN -> 'W'
        Log.ERROR -> 'E'
        Log.ASSERT -> 'A'
        else -> '?'
    }
}
