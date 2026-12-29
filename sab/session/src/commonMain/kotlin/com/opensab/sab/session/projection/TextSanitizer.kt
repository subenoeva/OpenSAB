package com.opensab.sab.session.projection

/**
 * An interface rather than a static object so that an implementation backed by
 * `android.icu.text.Transliterator` (romanizing Thai, Korean, Lao) can replace this default when a
 * motorcycle is bonded that needs it.
 */
fun interface TextSanitizer {
    /** [segmentDisplay] false means a colour cluster, or none identified yet: leave text as is. */
    fun sanitize(text: String, segmentDisplay: Boolean): String
}

/**
 * Strips diacritics and maps non-ASCII characters to standard Latin equivalents for segment / LCD
 * motorcycle clusters that lack fonts for Unicode scripts.
 *
 * Only canonical Unicode normalization depends on the platform.
 *
 * Deliberately outside the Hilt graph: callers depend on [TextSanitizer], and `provideTextSanitizer`
 * is the single binding. An `@Inject constructor` here would add a second one for the concrete
 * type, and the two would hand out different instances.
 */
class AsciiFoldingTextSanitizer : TextSanitizer {

    override fun sanitize(text: String, segmentDisplay: Boolean): String {
        if (!segmentDisplay || text.isEmpty()) return text
        return toAscii(text)
    }

    fun toAscii(text: String, fallbackChar: Char = '?'): String {
        if (text.isEmpty()) return text

        val replaced = buildString(text.length) {
            for (ch in text) {
                val direct = DIRECT_REPLACEMENTS[ch]
                if (direct != null) append(direct) else append(ch)
            }
        }

        // Match the Combining Diacritical Marks block the JVM sanitizer has always removed.
        val stripped = decomposeText(replaced).filterNot { it in '\u0300'..'\u036F' }

        // Emit a single fallback for a supplementary code point, even though it spans two chars.
        val ascii = buildString(stripped.length) {
            var index = 0
            while (index < stripped.length) {
                val ch = stripped[index++]
                if (ch.isHighSurrogate() && index < stripped.length && stripped[index].isLowSurrogate()) index++
                append(if (ch.code in 32..126 || ch == '\n' || ch == '\r' || ch == '\t') ch else fallbackChar)
            }
        }

        // A deleting replacement (the degree sign) can empty a non-empty string, and
        // ProjectionBuffer.putTlvText crashes on empty text with a ColorId present.
        return ascii.ifEmpty { fallbackChar.toString() }
    }

    companion object {
        private val DIRECT_REPLACEMENTS = mapOf(
            '—' to "-",
            '–' to "-",
            '―' to "-",
            '·' to "-",
            '«' to "\"",
            '»' to "\"",
            '“' to "\"",
            '”' to "\"",
            '‘' to "'",
            '’' to "'",
            // A temperature reads `24C` on a segment cluster, never `24?C`: the degree sign is not
            // a diacritic, so without this it would fall through to the fallback character.
            '°' to "",
            // The closing mark already asks: `¿Caída?` reads `Caida?`, never `?Caida?`.
            '¿' to "",
            '¡' to "",
            'º' to "o",
            'ª' to "a",
            '№' to "No",
            '…' to "..."
        )
    }
}
