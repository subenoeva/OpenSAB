package com.opensab.cluster.strip

import com.opensab.cluster.text.TextBudget
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.withoutBidiControls

/**
 * In one line, with nothing invisible: what a phone app wrote, as the band can show it. Empty when there is
 * nothing to read in it, and a popup without text is not allowed.
 */
internal fun String.forTheStrip(): String {
    val line = StringBuilder()
    for (char in withoutBidiControls()) {
        when {
            char.isWhitespace() -> if (line.isNotEmpty() && line.last() != ' ') line.append(' ')
            char.isInvisible() && char !in JOINERS -> Unit
            else -> line.append(char)
        }
    }
    return if (line.any { it != ' ' && it !in JOINERS }) line.trimEnd().toString() else ""
}

/** Cut where the cluster cuts it, so that the phone shows the same. */
internal fun String.cutTo(budget: TextBudget): String =
    ProjectionBuffer.truncateUtf8(this, budget.maxBytes).decodeToString()

private fun Char.isInvisible(): Boolean = category == CharCategory.FORMAT || category == CharCategory.CONTROL

/** Part of how Persian, the Indic scripts and composed emoji are spelled. */
private const val JOINERS = "\u200C\u200D"
