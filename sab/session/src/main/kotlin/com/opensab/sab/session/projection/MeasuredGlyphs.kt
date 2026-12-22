package com.opensab.sab.session.projection

import java.text.Normalizer

/**
 * Rewrites what a [com.opensab.sab.session.vehicle.MeasuredCluster] paints as `*`, and nothing else.
 *
 * Accented Latin, Greek, Cyrillic, plain arrows and the usual unit and maths symbols are painted, so
 * they pass. A character nobody has tried passes too: it is what the cluster is sent today.
 */
object MeasuredGlyphs {

    fun adapt(text: String): String {
        // Composed first: the panel has a glyph for `é` and none for an accent on its own.
        val composed = Normalizer.normalize(text, Normalizer.Form.NFC).replace("\r\n", " ")
        return buildString(composed.length) {
            for (ch in composed) {
                if (ch !in COMBINING_ACCENTS) append(replacementFor(ch))
            }
        }
    }

    /** Every glyph involved is in the basic plane, so a surrogate half falls through untouched. */
    private fun replacementFor(ch: Char): Char = when (ch) {
        '⇦' -> '←'
        '⇧' -> '↑'
        '⇨' -> '→'
        '⇩' -> '↓'
        '░' -> '-'
        in BLOCKS -> '#'
        '─', '━' -> '-'
        '│', '┃' -> '|'
        in BOXES -> '+'
        '◀' -> '<'
        '▶' -> '>'
        '▲' -> '^'
        '▼' -> 'v'
        in FIGURES -> '-'
        else -> if (ch.isISOControl()) ' ' else ch
    }

    private val COMBINING_ACCENTS = '\u0300'..'\u036F'
    private val BOXES = '\u2500'..'\u257F'
    private val BLOCKS = '\u2580'..'\u259F'
    private val FIGURES = '\u25A0'..'\u25FF'
}
