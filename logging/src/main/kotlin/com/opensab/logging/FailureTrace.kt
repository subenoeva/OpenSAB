package com.opensab.logging

import java.util.Collections
import java.util.IdentityHashMap

/**
 * What a failure may leave in the journal: the type of every link of its chain, causes and suppressed
 * included, and the frames that are code of this app.
 *
 * Never a message, not even our own: any library can quote a URL, a name or a token in one, and the
 * journal is a file riders share. A status code worth keeping gets its own log line.
 */
object FailureTrace {

    private const val OWN_CODE = "com.opensab."

    fun of(failure: Throwable): String = buildString {
        appendLink(failure, "", "", Collections.newSetFromMap(IdentityHashMap()))
    }.trimEnd('\n')

    private fun StringBuilder.appendLink(link: Throwable, indent: String, role: String, seen: MutableSet<Throwable>) {
        if (!seen.add(link)) return
        append(indent).append(role).append(link.javaClass.name).append('\n')
        link.stackTrace.filter { it.className.startsWith(OWN_CODE) }.forEach { frame ->
            append(indent).append("\tat ").append(frame).append('\n')
        }
        link.suppressed.forEach { appendLink(it, "$indent\t", "Suppressed: ", seen) }
        link.cause?.let { appendLink(it, indent, "Caused by: ", seen) }
    }
}
