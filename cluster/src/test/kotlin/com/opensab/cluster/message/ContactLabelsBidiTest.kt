package com.opensab.cluster.message

import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ContactLabelsBidiTest {

    private val thirtyLetters = "abcdefghijklmnopqrstuvwxyzABCD"

    @Test
    fun `a contact name keeps its thirty bytes`() {
        assertEquals(thirtyLetters, fitLine("\u2068$thirtyLetters\u2069"))
    }

    @Test
    fun `a contact label carries no direction marks`() {
        val contact = CallTarget("\u202A$thirtyLetters\u202C", "+34600123456", PhoneKind.MOBILE)

        assertEquals(listOf(thirtyLetters), contactLabels(listOf(contact)))
    }
}
