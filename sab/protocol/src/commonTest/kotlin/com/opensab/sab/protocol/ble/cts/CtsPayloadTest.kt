package com.opensab.sab.protocol.ble.cts

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class CtsPayloadTest {
    @Test
    fun currentTimeKeepsTheWireOrderAndAdjustmentReason() {
        assertContentEquals(
            byteArrayOf(0xEA.toByte(), 0x07, 8, 27, 12, 30, 45, 4, 0x80.toByte(), 1),
            CtsPayload.currentTime(2026, 8, 27, 12, 30, 45, 4, 500_000_000, 1)
        )
    }

    @Test
    fun currentTimeTruncatesToMillisecondsBeforeConvertingTo256ths() {
        fun fraction(nanos: Int) =
            CtsPayload.currentTime(2026, 1, 1, 0, 0, 0, 4, nanos, 0)[8].toInt() and 0xFF

        assertEquals(0, fraction(3_999_999))
        assertEquals(1, fraction(4_000_000))
        assertEquals(255, fraction(999_999_999))
    }

    @Test
    fun localTimeUsesSignedQuarterHoursIncludingAnyDaylightSavingAdjustment() {
        assertContentEquals(byteArrayOf(-14, 0), CtsPayload.localTimeInfo(-12_600))
        assertContentEquals(byteArrayOf(23, 0), CtsPayload.localTimeInfo(20_700))
        assertContentEquals(byteArrayOf(0, 0), CtsPayload.localTimeInfo(0))
    }
}
