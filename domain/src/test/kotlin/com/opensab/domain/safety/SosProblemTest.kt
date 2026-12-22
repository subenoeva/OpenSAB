package com.opensab.domain.safety

import org.junit.Assert.assertEquals
import org.junit.Test

class SosProblemTest {

    private val withContact = CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222")

    @Test
    fun aContactAndThePermissionAreEnough() =
        assertEquals(emptyList<SosProblem>(), withContact.sosProblems(smsAllowed = true))

    @Test
    fun eachMissingPieceIsNamed() {
        val nameOnly = CrashAlertSettings(enabled = true, emergencyContactName = "Ana", emergencyContactPhone = " ")
        assertEquals(listOf(SosProblem.NO_CONTACT), nameOnly.sosProblems(smsAllowed = true))
        assertEquals(listOf(SosProblem.SMS_NOT_ALLOWED), withContact.sosProblems(smsAllowed = false))
        assertEquals(listOf(SosProblem.NO_CONTACT, SosProblem.SMS_NOT_ALLOWED), nameOnly.sosProblems(smsAllowed = false))
    }

    private fun problemsOf(phone: String) =
        CrashAlertSettings(enabled = true, emergencyContactPhone = phone).sosProblems(smsAllowed = true)

    @Test
    fun aPhoneWithoutEnoughDigitsIsNoContact() {
        for (phone in listOf("", " ", "+", "12", "+1 2", "Ana", "()-")) {
            assertEquals("[$phone]", listOf(SosProblem.NO_CONTACT), problemsOf(phone))
        }
    }

    @Test
    fun shortAndInternationalNumbersAreContacts() {
        for (phone in listOf("112", "0600 11 12 22", "+34 600 111 222", "+1 (555) 010-0199", " 00447700900123 ")) {
            assertEquals("[$phone]", emptyList<SosProblem>(), problemsOf(phone))
        }
    }
}
