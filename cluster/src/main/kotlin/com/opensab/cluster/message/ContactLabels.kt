package com.opensab.cluster.message

import com.opensab.cluster.text.TextBudget
import com.opensab.domain.contacts.CallTarget
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.withoutBidiControls
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.sab.session.projection.MeasuredGlyphs

/**
 * One label per contact, in order, and no two that a cluster could show alike.
 *
 * Names that would read the same get the last digits of their number, or an ordinal when no digits
 * tell them apart. What is compared is the text at the end of its way, rewritten for each kind of
 * cluster and cut to the line, because that is all the rider gets to read.
 */
internal fun contactLabels(contacts: List<CallTarget>): List<String> {
    val names = contacts.map { fitLine(it.displayName) }
    val digits = contacts.map { asciiDigits(it.number) }
    val shown = names.map(::shownAs)
    val taken = shown.flatten().toMutableSet()
    return contacts.indices.map { index ->
        val twins = contacts.indices.filter { it != index && shown[it].any(shown[index]::contains) }
        if (twins.isEmpty()) return@map names[index]
        val byNumber = (MIN_DIGITS..minOf(digits[index].length, MAX_DIGITS)).asSequence()
            .map { length -> digits[index].takeLast(length) }
            .filter { tail -> twins.none { digits[it].takeLast(tail.length) == tail } }
            .map { " $it" }
        val byOrder = generateSequence(1) { it + 1 }.map { " ($it)" }
        (byNumber + byOrder)
            .map { suffix -> fitBefore(suffix, names[index]) + suffix }
            .first { label -> shownAs(label).let { it.none(taken::contains) && taken.addAll(it) } }
    }
}

/** What one cluster line holds of [text], once the marks that draw nothing are out of it. */
internal fun fitLine(text: String): String =
    ProjectionBuffer.truncateUtf8(text.withoutBidiControls(), TextBudget.LINE.maxBytes).toString(Charsets.UTF_8)

/** The rewritings a text can go through on its way to a cluster; see `VehicleFramePolicy`. */
private val REWRITINGS: List<(String) -> String> = listOf(
    { it },
    { AsciiFoldingTextSanitizer().toAscii(it) },
    MeasuredGlyphs::adapt
)

/** [label] on each kind of cluster, without the spaces and marks that take no ink. */
private fun shownAs(label: String): Set<Pair<Int, String>> =
    REWRITINGS.mapIndexed { cluster, rewrite -> cluster to fitLine(rewrite(label)).replace(INVISIBLE, "") }.toSet()

/** As much of [name] as leaves room for the whole [suffix] on every cluster: folding can lengthen it. */
private fun fitBefore(suffix: String, name: String): String {
    var kept = name
    while (kept.isNotEmpty() && REWRITINGS.any { it(kept + suffix).toByteArray().size > TextBudget.LINE.maxBytes }) {
        kept = kept.substring(0, kept.offsetByCodePoints(kept.length, -1))
    }
    return kept
}

/** The digits of [number] in any script, written 0 to 9. */
private fun asciiDigits(number: String): String = buildString {
    number.codePoints().forEach { codePoint ->
        val digit = Character.digit(codePoint, 10)
        if (digit >= 0) append(digit)
    }
}

private val INVISIBLE = Regex("[\\p{Z}\\p{Cc}\\p{Cf}]+")
private const val MIN_DIGITS = 4
private const val MAX_DIGITS = 15
