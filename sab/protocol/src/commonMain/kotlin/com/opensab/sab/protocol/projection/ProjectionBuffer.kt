package com.opensab.sab.protocol.projection

import com.opensab.sab.protocol.assignment.ColorId

object ProjectionBuffer {

    const val MAX_TEXT_BYTES: Int = 30
    const val MAX_POPUP_TEXT_BYTES: Int = 90

    /**
     * Writes the length alone (0x00) when [text] is empty/null (colorId must be null),
     * otherwise length + truncated UTF-8 bytes + colorId.id (colorId must NOT be null).
     */
    fun FrameBuffer.putTlvText(text: String?, colorId: ColorId?, maxBytes: Int) {
        if (text.isNullOrEmpty()) {
            require(colorId == null) { "ColorId must be null when text is empty" }
            write(0x00)
        } else {
            require(colorId != null) { "ColorId must not be null when text is present" }
            val truncatedBytes = truncateUtf8(text, maxBytes)
            write(truncatedBytes.size and 0xFF)
            write(truncatedBytes)
            write(colorId.id and 0xFF)
        }
    }

    /**
     * Writes nothing when [id] is null: the field disappears from the frame. A 0x00 in its place
     * shifts every later offset and the BTU rejects the frame.
     */
    fun FrameBuffer.putIdOrOmit(id: Int?) {
        if (id != null) {
            write(id and 0xFF)
        }
    }

    fun FrameBuffer.putIdOrZero(id: Int?) {
        if (id != null) {
            write(id and 0xFF)
        } else {
            write(0x00)
        }
    }

    /** Truncates by Unicode code points so no multi-byte character is cut in half. */
    fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        var byteCount = 0
        var charIndex = 0
        var repaired: StringBuilder? = null
        while (charIndex < text.length) {
            val unit = text[charIndex]
            val pair = unit.isHighSurrogate() && text.getOrNull(charIndex + 1)?.isLowSurrogate() == true
            val codePointByteLen = when {
                unit.code < 0x80 -> 1
                unit.code < 0x800 -> 2
                pair -> 4
                else -> 3
            }
            if (byteCount + codePointByteLen > maxBytes) {
                break
            }
            byteCount += codePointByteLen
            val next = charIndex + if (pair) 2 else 1
            if (unit.isSurrogate() && !pair) {
                // Java counts an unpaired surrogate as three bytes but encodes it as '?'.
                if (repaired == null) repaired = StringBuilder(text.substring(0, charIndex))
                repaired.append('?')
            } else {
                repaired?.appendRange(text, charIndex, next)
            }
            charIndex = next
        }
        return repaired?.toString()?.encodeToByteArray() ?: text.encodeToByteArray(endIndex = charIndex)
    }

    /** Present when non-null and different from 0 (IC_NONE). */
    fun isPresent(id: Int?): Boolean = id != null && id != 0

    fun isPresent(iconId: IconId?): Boolean = iconId != null && iconId != IconId.IC_NONE
}
