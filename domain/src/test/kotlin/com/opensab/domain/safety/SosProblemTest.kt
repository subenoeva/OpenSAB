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
}
