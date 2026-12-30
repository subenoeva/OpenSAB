package com.opensab.sab.protocol.vehicle

object VehicleInfoParsers {

    fun parseSingleByte(bytes: ByteArray?): Int {
        if (bytes == null || bytes.isEmpty()) return 0
        return bytes[0].toInt() and 0xFF
    }

    /** Null when there is no byte, for a field where 0 already means something. */
    fun parseSingleByteOrNull(bytes: ByteArray?): Int? = bytes?.firstOrNull()?.let { it.toInt() and 0xFF }

    /**
     * The series code is a little-endian value of 1, 2 or 4 bytes, written with two hex digits for
     * each: `[0x36, 0x05]` is series "0536". Any other length gives an empty string.
     */
    fun parseSeriesCode(bytes: ByteArray?): String {
        if (bytes == null || bytes.size !in SERIES_CODE_SIZES) return ""
        // A Long, so that four high bytes do not come out negative.
        val value = bytes.foldRight(0L) { byte, higher -> (higher shl 8) or (byte.toLong() and 0xFF) }
        return value.toString(16).uppercase().padStart(bytes.size * 2, '0')
    }

    private val SERIES_CODE_SIZES = setOf(1, 2, 4)
}
