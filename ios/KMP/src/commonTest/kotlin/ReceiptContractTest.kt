package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReceiptContractTest {
    @Test
    fun acceptedRequestIsOnlyAnAcknowledgement() {
        val result = ReceiptResult.decode(byteArrayOf(0x0A, 5, 1))
        assertNull(result.error)
        val ack = assertNotNull(result.receipt)
        assertEquals(CommandId.REQUEST_SAB_MODE, ack.commandId)
        assertEquals(5, ack.requestId)
        assertTrue(ack.isSuccess)
        assertNull(ack.errorPosition)
        // 09 is a separate input notification, never a receipt.
        assertEquals(ReceiptError.LENGTH, ReceiptResult.decode(byteArrayOf(9)).error)
    }

    @Test
    fun rejectsMalformedPacketsWithoutThrowingAtTheBoundary() {
        for (size in listOf(0, 1, 2, 5, 256)) {
            val result = ReceiptResult.decode(ByteArray(size))
            assertNull(result.receipt)
            assertNull(result.rawStatus)
            assertEquals(ReceiptError.LENGTH, result.error)
        }
        for (code in 0..255) {
            val result = ReceiptResult.decode(byteArrayOf(code.toByte(), 1, 0))
            if (code in listOf(1, 2, 3, 10, 11)) {
                assertNull(result.error)
                assertEquals(code, assertNotNull(result.receipt).commandId.value)
            } else {
                assertNull(result.receipt)
                assertEquals(ReceiptError.COMMAND, result.error)
            }
        }
    }

    @Test
    fun preservesAllStatusBytesAndUnsignedFields() {
        for (status in 0..255) {
            val result = ReceiptResult.decode(byteArrayOf(1, -1, status.toByte(), -128))
            val ack = assertNotNull(result.receipt)
            assertEquals(255, ack.requestId)
            assertEquals(128, ack.errorPosition)
            assertEquals(status, result.rawStatus)
            assertEquals(status == 0 || status == 1, ack.isSuccess)
            assertEquals(status !in listOf(0, 1, 11, 12, 13), ack.status == ReceiptStatus.UNKNOWN)
        }
        assertFalse(ReceiptParser.parse(byteArrayOf(1, 1, 13)).isSuccess)
    }
}
