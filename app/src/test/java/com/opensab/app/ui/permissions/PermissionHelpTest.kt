package com.opensab.app.ui.permissions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionHelpTest {

    private class Memory(override var lifted: Boolean = false) : RestrictionMemory

    private fun entry(id: PermissionId) = PermissionCatalog.entriesFor(sdkInt = 36).single { it.id == id }

    private fun fromFile(sdkInt: Int, memory: RestrictionMemory = Memory()) =
        RestrictedSettings(FakePermissionProbe(sdkInt = sdkInt, installedFromFile = true), memory)

    private fun RestrictedSettings.afterDialog(id: PermissionId, before: Boolean, after: Boolean, granted: Boolean = false) =
        helpAfter(entry(id), granted, couldExplainBefore = before, canExplainNow = after)

    @Test
    fun `should help when Android refused without asking`() {
        val store = RestrictedSettings(FakePermissionProbe(sdkInt = 36, installedFromFile = false), Memory())

        assertEquals(PermissionHelp.APP_INFO, store.afterDialog(PermissionId.SEND_SMS, before = false, after = false))
        assertEquals(PermissionHelp.APP_INFO, fromFile(36).afterDialog(PermissionId.MICROPHONE, before = false, after = false))
    }

    @Test
    fun `should say nothing to somebody who was asked and refused`() {
        assertNull(fromFile(36).afterDialog(PermissionId.SEND_SMS, before = false, after = true))
        assertNull(fromFile(36).afterDialog(PermissionId.SEND_SMS, before = true, after = false))
        assertNull(fromFile(36).afterDialog(PermissionId.MICROPHONE, before = true, after = true))
    }

    @Test
    fun `should say nothing once it is granted`() {
        assertNull(fromFile(36).afterDialog(PermissionId.SEND_SMS, before = false, after = false, granted = true))
        assertNull(fromFile(36).afterDialog(PermissionId.NOTIFICATION_ACCESS, before = false, after = false, granted = true))
    }

    @Test
    fun `should explain the restriction of the SMS from Android 15 on`() {
        assertEquals(PermissionHelp.RESTRICTED, fromFile(35).afterDialog(PermissionId.SEND_SMS, before = false, after = false))
        assertEquals(PermissionHelp.APP_INFO, fromFile(34).afterDialog(PermissionId.SEND_SMS, before = false, after = false))
    }

    /** Refused once on Android 14 and restricted since the phone moved to 15: the flag is left from then. */
    @Test
    fun `should explain the restriction when an old refusal is still remembered`() {
        assertEquals(PermissionHelp.RESTRICTED, fromFile(35).afterDialog(PermissionId.SEND_SMS, before = true, after = true))
    }

    @Test
    fun `should explain the restriction of the special accesses on coming back without them`() {
        fun help(sdkInt: Int, id: PermissionId) = fromFile(sdkInt).afterDialog(id, before = false, after = false)

        assertNull(help(32, PermissionId.NOTIFICATION_ACCESS))
        assertEquals(PermissionHelp.RESTRICTED, help(33, PermissionId.NOTIFICATION_ACCESS))
        assertNull(help(34, PermissionId.DRAW_OVERLAYS))
        assertEquals(PermissionHelp.RESTRICTED, help(35, PermissionId.DRAW_OVERLAYS))
        assertNull(help(36, PermissionId.BATTERY_UNRESTRICTED))
        assertNull(help(36, PermissionId.BLUETOOTH_ENABLED))
    }

    /** Android lifts it for the whole app at once, and an update keeps it lifted. */
    @Test
    fun `should not send anybody to the menu once the question has been seen`() {
        val memory = Memory()
        fromFile(36, memory).afterDialog(PermissionId.SEND_SMS, before = false, after = true)

        assertTrue(memory.lifted)
        assertEquals(PermissionHelp.APP_INFO, fromFile(36, memory).afterDialog(PermissionId.SEND_SMS, before = false, after = false))
        assertNull(fromFile(36, memory).afterDialog(PermissionId.NOTIFICATION_ACCESS, before = false, after = false))
    }

    @Test
    fun `should learn nothing from a permission that is never restricted`() {
        val memory = Memory()
        fromFile(36, memory).afterDialog(PermissionId.MICROPHONE, before = false, after = true)
        fromFile(34, memory).afterDialog(PermissionId.SEND_SMS, before = false, after = false, granted = true)

        assertFalse(memory.lifted)
    }
}
