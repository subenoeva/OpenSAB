package com.opensab.sab.protocol.ble.cts

/** Current Time Service wire format. The host resolves calendar and time zone values. */
object CtsPayload {
    /** ISO weekday uses Monday = 1. The BTU receives the year in little-endian order. */
    fun currentTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        dayOfWeek: Int,
        nanosecond: Int,
        adjustReason: Byte
    ): ByteArray {
        val fraction = ((nanosecond / 1_000_000L) * 256 / 1000).toInt().coerceIn(0, 255)
        return byteArrayOf(
            year.toByte(), (year ushr 8).toByte(), month.toByte(), day.toByte(),
            hour.toByte(), minute.toByte(), second.toByte(), dayOfWeek.toByte(),
            fraction.toByte(), adjustReason
        )
    }

    /** The total UTC offset already includes summer time, so the DST byte stays zero. */
    fun localTimeInfo(offsetSeconds: Int): ByteArray = byteArrayOf((offsetSeconds / 60 / 15).toByte(), 0)
}
