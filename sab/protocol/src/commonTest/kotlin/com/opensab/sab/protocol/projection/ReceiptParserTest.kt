package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReceiptParserTest {

    @Test
    fun parseGoldenVectorG5OkReceipt() {
        val payload = byteArrayOf(0x01, 0x01, 0x01)
        val receipt = ReceiptParser.parse(payload)

        assertEquals(CommandId.MYSTERY_BOX, receipt.commandId)
        assertEquals(0x01, receipt.requestId)
        assertEquals(ReceiptStatus.SUCCESS, receipt.status)
        assertNull(receipt.errorPosition)
        assertTrue(receipt.isSuccess)
    }

    @Test
    fun parseLegacyOkReceiptWithZeroStatus() {
        val payload = byteArrayOf(0x01, 0x01, 0x00)
        val receipt = ReceiptParser.parse(payload)

        assertEquals(CommandId.MYSTERY_BOX, receipt.commandId)
        assertEquals(0x01, receipt.requestId)
        assertEquals(ReceiptStatus.SUCCESS_ALT, receipt.status)
        assertNull(receipt.errorPosition)
        assertTrue(receipt.isSuccess)
    }

    @Test
    fun parseGoldenVectorG6ErrorReceiptWithPosition() {
        val payload = byteArrayOf(0x01, 0x01, 0x0C, 0x04)
        val receipt = ReceiptParser.parse(payload)

        assertEquals(CommandId.MYSTERY_BOX, receipt.commandId)
        assertEquals(0x01, receipt.requestId)
        assertEquals(ReceiptStatus.INVALID_PARAMETERS, receipt.status)
        assertEquals(4, receipt.errorPosition)
        assertFalse(receipt.isSuccess)
    }

    @Test
    fun parseRequestSabModeReceipt() {
        val payload = byteArrayOf(0x0A, 0x05, 0x01)
        val receipt = ReceiptParser.parse(payload)

        assertEquals(CommandId.REQUEST_SAB_MODE, receipt.commandId)
        assertEquals(0x05, receipt.requestId)
        assertEquals(ReceiptStatus.SUCCESS, receipt.status)
        assertNull(receipt.errorPosition)
        assertTrue(receipt.isSuccess)
    }

    @Test
    fun aStatusNobodyKnowsKeepsItsByte() {
        val receipt = ReceiptParser.parse(byteArrayOf(0x01, 0x01, 0x42))

        assertEquals(ReceiptStatus.UNKNOWN, receipt.status)
        assertFalse(receipt.isSuccess)
        assertEquals(0x42, receipt.rawStatus)
    }

    @Test
    fun parseTooSmallPayloadThrowsIllegalArgumentException() {
        val exception = assertFailsWith<IllegalArgumentException> {
            ReceiptParser.parse(byteArrayOf(0x01, 0x01))
        }
        assertTrue(
            exception.message?.contains("too small", ignoreCase = true) == true,
            "Exception message must mention 'too small'"
        )
    }

    @Test
    fun parseTooBigPayloadThrowsIllegalArgumentException() {
        val exception = assertFailsWith<IllegalArgumentException> {
            ReceiptParser.parse(byteArrayOf(0x01, 0x01, 0x00, 0x00, 0x00))
        }
        assertTrue(
            exception.message?.contains("too big", ignoreCase = true) == true,
            "Exception message must mention 'too big'"
        )
    }

    @Test
    fun parseInvalidCommandIdThrowsIllegalArgumentException() {
        val exception = assertFailsWith<IllegalArgumentException> {
            ReceiptParser.parse(byteArrayOf(0x7F, 0x01, 0x00))
        }
        assertTrue(
            exception.message?.contains("not valid", ignoreCase = true) == true ||
                exception.message?.contains("invalid", ignoreCase = true) == true,
            "Exception message must mention receipt id or command validity"
        )
    }

    @Test
    fun receiptsAreEqualIfAndOnlyIfRequestIdMatches() {
        val r1 = Receipt(CommandId.MYSTERY_BOX, 5, ReceiptStatus.SUCCESS)
        val r2 = Receipt(CommandId.POP_UP, 5, ReceiptStatus.INVALID_PARAMETERS, errorPosition = 4)
        val r3 = Receipt(CommandId.MYSTERY_BOX, 6, ReceiptStatus.SUCCESS)

        assertEquals(r1, r2)
        assertFalse(r1 == r3)
        assertEquals(r1.hashCode(), r2.hashCode())
    }

    @Test
    fun invalidCommandErrorsKeepPaddedUppercaseHex() {
        for ((byte, expected) in listOf(0x0F to "0F", 0xFE to "FE")) {
            val error = assertFailsWith<IllegalArgumentException> {
                ReceiptParser.parse(byteArrayOf(byte.toByte(), 1, 0))
            }
            assertEquals("Unexpected Receipt | Receipt Id not valid: 0x$expected", error.message)
        }
    }
}
