package com.opensab.sab.protocol.projection

/**
 * This text without the invisible characters that only set the writing direction.
 *
 * Phones wrap names and numbers in them. The cluster draws nothing for them, but each takes two or
 * three of the thirty bytes of a line, so they have to go before the text is measured or cut.
 *
 * The joiners `U+200C` and `U+200D` stay: they are part of how Persian, the Indic scripts and composed
 * emoji are spelled.
 */
fun String.withoutBidiControls(): String = filterNot(Char::isBidiControl)

private fun Char.isBidiControl(): Boolean = when (this) {
    '\u061C', '\u200E', '\u200F', in '\u202A'..'\u202E', in '\u2066'..'\u2069' -> true
    else -> false
}
