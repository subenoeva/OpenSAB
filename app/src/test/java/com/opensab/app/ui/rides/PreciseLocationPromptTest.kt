package com.opensab.app.ui.rides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreciseLocationPromptTest {

    @Test
    fun withTheLogOffNothingIsAsked() {
        assertEquals(PreciseLocationNeed.NONE, PreciseLocationPrompt.need(rideLogOn = false, fine = false, coarse = false, blocked = false))
    }

    @Test
    fun withPreciseLocationGrantedNothingIsAsked() {
        assertEquals(PreciseLocationNeed.NONE, PreciseLocationPrompt.need(rideLogOn = true, fine = true, coarse = true, blocked = false))
    }

    @Test
    fun withNoLocationAtAllItIsAskedFor() {
        assertEquals(PreciseLocationNeed.ASK, PreciseLocationPrompt.need(rideLogOn = true, fine = false, coarse = false, blocked = false))
    }

    @Test
    fun withOnlyApproximateLocationTheUpgradeIsAskedFor() {
        assertEquals(PreciseLocationNeed.UPGRADE, PreciseLocationPrompt.need(rideLogOn = true, fine = false, coarse = true, blocked = false))
    }

    @Test
    fun onceAndroidNoLongerShowsTheDialogTheRiderIsSentToTheAppSettings() {
        assertEquals(PreciseLocationNeed.OPEN_SETTINGS, PreciseLocationPrompt.need(rideLogOn = true, fine = false, coarse = true, blocked = true))
        assertEquals(PreciseLocationNeed.OPEN_SETTINGS, PreciseLocationPrompt.need(rideLogOn = true, fine = false, coarse = false, blocked = true))
    }

    @Test
    fun aDenialIsFinalOnlyWhenAskedBeforeAndAndroidWouldShowNoRationale() {
        assertTrue(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = false, fine = false, coarse = false, rationale = false))
        assertFalse(PreciseLocationPrompt.blocked(asked = false, upgradeAsked = false, fine = false, coarse = false, rationale = false))
        assertFalse(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = false, fine = false, coarse = false, rationale = true))
        assertFalse(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = false, fine = true, coarse = false, rationale = false))
    }

    @Test
    fun theUpdateNoticeShowsOnceToARiderPastTheIntroWhoLacksPreciseLocation() {
        assertTrue(PreciseLocationPrompt.showUpdateNotice(PreciseLocationNeed.UPGRADE, introSeen = true, noticeShown = false))
        assertFalse(PreciseLocationPrompt.showUpdateNotice(PreciseLocationNeed.UPGRADE, introSeen = true, noticeShown = true))
        assertFalse(PreciseLocationPrompt.showUpdateNotice(PreciseLocationNeed.UPGRADE, introSeen = false, noticeShown = false))
        assertFalse(PreciseLocationPrompt.showUpdateNotice(PreciseLocationNeed.NONE, introSeen = true, noticeShown = false))
    }

    /** Android 12 and later still offer to go from approximate to precise, and show no rationale before the first offer. */
    @Test
    fun choosingApproximateIsNotRefusingPrecise() {
        assertFalse(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = false, fine = false, coarse = true, rationale = false))
        assertFalse(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = true, fine = false, coarse = true, rationale = true))
        assertTrue(PreciseLocationPrompt.blocked(asked = true, upgradeAsked = true, fine = false, coarse = true, rationale = false))
    }
}
