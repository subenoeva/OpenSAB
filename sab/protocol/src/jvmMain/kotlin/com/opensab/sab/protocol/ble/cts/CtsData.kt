package com.opensab.sab.protocol.ble.cts

import java.time.LocalDateTime
import java.time.ZonedDateTime

/** JVM calendar adapter for the Bluetooth SIG Current Time Service (0x1805). */
object CtsData {
    /** Current Time characteristic (0x2A2B). */
    fun buildCurrentTimePayload(
        dateTime: LocalDateTime = LocalDateTime.now(),
        adjustReason: Byte = 0
    ): ByteArray = CtsPayload.currentTime(
        dateTime.year, dateTime.monthValue, dateTime.dayOfMonth,
        dateTime.hour, dateTime.minute, dateTime.second, dateTime.dayOfWeek.value,
        dateTime.nano, adjustReason
    )

    /** Local Time Information characteristic (0x2A0F). */
    fun buildLocalTimeInfoPayload(
        zonedDateTime: ZonedDateTime = ZonedDateTime.now()
    ): ByteArray = CtsPayload.localTimeInfo(zonedDateTime.offset.totalSeconds)
}
