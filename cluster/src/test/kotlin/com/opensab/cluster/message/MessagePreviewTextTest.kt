package com.opensab.cluster.message

import com.opensab.domain.message.MessageInfo
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.MessagePreviewMode.SENDER
import com.opensab.domain.settings.MessagePreviewMode.SENDER_AND_TEXT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePreviewTextTest {

    private val ana = MessageInfo("Ana", "On my way", appName = "Chat", timestamp = 1)
    private val group = MessageInfo("Sunday ride", "Ana: On my way", appName = "Chat", timestamp = 1)

    private fun text(message: MessageInfo, mode: MessagePreviewMode) = messagePreviewText(message, mode, "Messages")

    @Test
    fun withTheSenderOnlyTheMessageIsNeverRead() {
        assertEquals("Messages: Ana", text(ana, SENDER))
        assertEquals("a group does not say who wrote", "Messages: Sunday ride", text(group, SENDER))

        val titled = ana.copy(sender = "Ana: On my way", isSenderFromTitle = true)
        assertEquals("Messages: Chat", text(titled, SENDER))
        assertEquals("Messages", text(titled.copy(appName = null), SENDER))
        assertEquals("Messages", text(ana.copy(sender = ""), SENDER))
    }

    @Test
    fun withTheTextItSaysWhoAndWhat() {
        assertEquals("Ana: On my way", text(ana, SENDER_AND_TEXT))
        assertEquals("Sunday ride: Ana: On my way", text(group, SENDER_AND_TEXT))
        assertEquals("Messages: On my way", text(ana.copy(sender = ""), SENDER_AND_TEXT))
        assertEquals("Title: text", text(ana.copy(sender = "Title", body = "text", isSenderFromTitle = true), SENDER_AND_TEXT))
        assertEquals("in one line", "Ana: On my way", text(ana.copy(sender = "\u2068Ana\u2069", body = "On\n my\tway "), SENDER_AND_TEXT))
    }

    @Test
    fun aMessageWithNothingToReadNamesItsSender() {
        for (blank in listOf("  ", "\n\r\n\t", "\u2066\u200F\u2069 ")) {
            assertEquals("Messages: Ana", text(ana.copy(body = blank), SENDER_AND_TEXT))
            assertEquals("Messages", text(ana.copy(sender = blank, body = blank), SENDER_AND_TEXT))
        }
    }

    @Test
    fun itFitsTheBand() {
        val long = text(ana.copy(sender = "s".repeat(200), body = "b".repeat(200)), SENDER_AND_TEXT)
        assertEquals("s".repeat(30) + ": " + "b".repeat(58), long)
        assertEquals("Messages: " + "s".repeat(30), text(ana.copy(sender = "s".repeat(200)), SENDER))

        for (letter in listOf("🏍", "م", "Ж")) for (shift in 0..3) {
            val body = "b".repeat(shift) + letter.repeat(100)
            for (sender in listOf("Ana", letter.repeat(50))) {
                val line = text(ana.copy(sender = sender, body = body), SENDER_AND_TEXT)
                assertTrue(line, line.toByteArray().size in 80..90)
                assertFalse(line, '\uFFFD' in line || '?' in line)
            }
        }
    }

    @Test
    fun offHasNothingToSay() {
        assertThrows(IllegalArgumentException::class.java) { text(ana, MessagePreviewMode.OFF) }
    }
}
