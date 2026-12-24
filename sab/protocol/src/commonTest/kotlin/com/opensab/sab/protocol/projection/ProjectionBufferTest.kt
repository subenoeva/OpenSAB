package com.opensab.sab.protocol.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ProjectionBuffer.putIdOrOmit
import com.opensab.sab.protocol.projection.ProjectionBuffer.putIdOrZero
import com.opensab.sab.protocol.projection.ProjectionBuffer.putTlvText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProjectionBufferTest {

    @Test
    fun shouldWriteSingleZeroByteWhenTextIsEmpty() {
        val out = FrameBuffer()
        out.putTlvText(text = "", colorId = null, maxBytes = ProjectionBuffer.MAX_TEXT_BYTES)
        assertContentEquals(byteArrayOf(0x00), out.toByteArray())

        val outNull = FrameBuffer()
        outNull.putTlvText(text = null, colorId = null, maxBytes = ProjectionBuffer.MAX_TEXT_BYTES)
        assertContentEquals(byteArrayOf(0x00), outNull.toByteArray())
    }

    @Test
    fun shouldThrowWhenTextIsNotEmptyAndColorIdIsNull() {
        val out = FrameBuffer()
        val exception = assertFailsWith<IllegalArgumentException> {
            out.putTlvText(text = "Hola", colorId = null, maxBytes = ProjectionBuffer.MAX_TEXT_BYTES)
        }
        assertTrue(
            exception.message?.contains("color", ignoreCase = true) == true,
            "Exception message must mention colorId requirement"
        )
    }

    @Test
    fun shouldThrowWhenTextIsEmptyAndColorIdIsNotNull() {
        val out = FrameBuffer()
        val exception = assertFailsWith<IllegalArgumentException> {
            out.putTlvText(text = "", colorId = ColorId.PURE_WHITE, maxBytes = ProjectionBuffer.MAX_TEXT_BYTES)
        }
        assertTrue(
            exception.message?.contains("color", ignoreCase = true) == true,
            "Exception message must mention colorId must be null for empty text"
        )
    }

    @Test
    fun shouldWriteLenTextAndColorWhenTextIsPresent() {
        val out = FrameBuffer()
        out.putTlvText(text = "Menu", colorId = ColorId.PURE_WHITE, maxBytes = ProjectionBuffer.MAX_TEXT_BYTES)
        val expected = byteArrayOf(0x04, 0x4D, 0x65, 0x6E, 0x75, 0x00)
        assertContentEquals(expected, out.toByteArray())
    }

    @Test
    fun shouldWriteNoBytesWhenOmittableIdIsNull() {
        val out = FrameBuffer()
        out.putIdOrOmit(null)
        assertEquals(0, out.toByteArray().size)
    }

    @Test
    fun shouldWriteOneByteWhenOmittableIdIsPresent() {
        val out = FrameBuffer()
        out.putIdOrOmit(0x05)
        assertContentEquals(byteArrayOf(0x05), out.toByteArray())
    }

    @Test
    fun shouldWriteExplicitZeroWhenSentinelIdIsNull() {
        val out = FrameBuffer()
        out.putIdOrZero(null)
        assertContentEquals(byteArrayOf(0x00), out.toByteArray())
    }

    @Test
    fun shouldWriteOneByteWhenSentinelIdIsPresent() {
        val out = FrameBuffer()
        out.putIdOrZero(0x07)
        assertContentEquals(byteArrayOf(0x07), out.toByteArray())
    }

    @Test
    fun shouldNotSplitMultiByteCodePointWhenTruncating() {
        // 20 times 'ñ' (each 2 bytes UTF-8), total 40 bytes. With maxBytes=30 -> 15 chars = 30 bytes
        val textSpan = "ñ".repeat(20)
        val truncated = ProjectionBuffer.truncateUtf8(textSpan, 30)
        assertEquals(30, truncated.size)
        assertEquals("ñ".repeat(15), truncated.decodeToString())

        // 8 emoji music notes 🎵 (each 4 bytes UTF-8), total 32 bytes. With maxBytes=30 -> 7 chars = 28 bytes
        val emojis = "🎵".repeat(8)
        val truncatedEmojis = ProjectionBuffer.truncateUtf8(emojis, 30)
        assertEquals(28, truncatedEmojis.size)
        assertEquals("🎵".repeat(7), truncatedEmojis.decodeToString())
    }

    @Test
    fun shouldReportPresenceCorrectly() {
        assertFalse(ProjectionBuffer.isPresent(null as Int?))
        assertFalse(ProjectionBuffer.isPresent(null as IconId?))
        assertFalse(ProjectionBuffer.isPresent(0))
        assertFalse(ProjectionBuffer.isPresent(IconId.IC_NONE))
        assertTrue(ProjectionBuffer.isPresent(1))
        assertTrue(ProjectionBuffer.isPresent(IconId.DA_TURN_RIGHT))
        assertTrue(ProjectionBuffer.isPresent(255))
    }

    @Test
    fun truncationKeepsJavaUtf8ReplacementAndOriginalByteBudget() {
        val text = "a\uD800b🎵\uDC00"
        assertEquals("", ProjectionBuffer.truncateUtf8(text, -1).decodeToString())
        assertEquals("a", ProjectionBuffer.truncateUtf8(text, 3).decodeToString())
        assertEquals("a?", ProjectionBuffer.truncateUtf8(text, 4).decodeToString())
        assertEquals("a?b", ProjectionBuffer.truncateUtf8(text, 8).decodeToString())
        assertEquals("a?b🎵", ProjectionBuffer.truncateUtf8(text, 9).decodeToString())
        assertEquals("a?b🎵?", ProjectionBuffer.truncateUtf8(text, 12).decodeToString())
    }

    @Test
    fun outputBufferGrowsAndReturnsIndependentCopies() {
        val out = FrameBuffer()
        val block = ByteArray(256) { it.toByte() }
        out.write(block)
        val snapshot = out.toByteArray()
        out.write(0x1FF)
        assertContentEquals(block, snapshot)
        snapshot[0] = 4
        assertContentEquals(block + (-1).toByte(), out.toByteArray())
    }
}
