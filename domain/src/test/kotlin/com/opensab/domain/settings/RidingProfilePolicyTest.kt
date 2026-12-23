package com.opensab.domain.settings

import com.opensab.domain.settings.RidingProfile.MOUNT
import com.opensab.domain.settings.RidingProfile.POCKET
import com.opensab.domain.settings.RidingSetting.AUTO_OPEN
import com.opensab.domain.settings.RidingSetting.SCREEN_ON
import com.opensab.domain.settings.RidingSetting.VOICE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RidingProfilePolicyTest {

    private val all = RidingSetting.entries
    private val fresh = AppSettings(permissionsIntroSeen = true)

    private fun AppSettings.with(profile: RidingProfile?, offered: Collection<RidingSetting> = all) = RidingProfilePolicy.apply(this, profile, offered)
    private fun AppSettings.byHand(edit: (AppSettings) -> AppSettings) = RidingProfilePolicy.edited(this, edit(this))
    private fun AppSettings.values() = Triple(autoOpenRiding, keepScreenOnWhileRiding, voiceVerbosity)

    @Test
    fun eachProfileProposesItsOwnAndCanBeSwitched() {
        val mount = fresh.with(MOUNT)
        assertEquals(Triple(true, true, VoiceVerbosity.STANDARD), mount.values())
        val pocket = mount.with(POCKET)
        assertEquals(Triple(false, false, VoiceVerbosity.ADVANCED), pocket.values())
        assertEquals(POCKET, pocket.ridingProfile)
        assertEquals("again", mount, pocket.with(MOUNT))
    }

    @Test
    fun aProfileTouchesNothingElse() {
        val own = fresh.copy(autoConnect = false, showOnLockScreen = false, soundCuesEnabled = false)
        for (profile in RidingProfile.entries) {
            val after = own.with(profile)
            val rest = after.copy(
                autoOpenRiding = own.autoOpenRiding, keepScreenOnWhileRiding = own.keepScreenOnWhileRiding, voiceVerbosity = own.voiceVerbosity,
                ridingProfile = null, ridingProfileAsked = false, autoOpenOffered = false,
            )
            assertEquals(own, rest)
        }
    }

    @Test
    fun whatIsShownIsWhatChanges() {
        assertEquals(listOf(AUTO_OPEN, VOICE), RidingProfilePolicy.changes(fresh, MOUNT, all))
        assertEquals(listOf(SCREEN_ON), RidingProfilePolicy.changes(fresh, POCKET, all))
        assertEquals("nothing left to change", emptyList<RidingSetting>(), RidingProfilePolicy.changes(fresh.with(MOUNT), MOUNT, all))
    }

    @Test
    fun whatTheRiderSetByHandStaysThroughEveryProfile() {
        val edited = fresh.with(MOUNT).byHand { it.copy(voiceVerbosity = VoiceVerbosity.ADVANCED) }
        assertEquals(listOf(VOICE), RidingProfilePolicy.kept(edited, MOUNT, all))
        assertEquals(VoiceVerbosity.ADVANCED, edited.with(MOUNT).voiceVerbosity)

        val screen = fresh.byHand { it.copy(keepScreenOnWhileRiding = false) }.byHand { it.copy(keepScreenOnWhileRiding = true) }
        assertTrue("also if it was put back", screen.with(POCKET).keepScreenOnWhileRiding)
        assertFalse("the rest still follows", edited.with(POCKET).keepScreenOnWhileRiding)
    }

    @Test
    fun editingAnythingElseMakesNothingManual() {
        assertEquals(emptySet<String>(), fresh.byHand { it.copy(autoConnect = false, themeMode = ThemeMode.DARK) }.manualRidingSettings)
    }

    @Test
    fun aSilencedVoiceIsNeverTurnedOnWhoeverSilencedIt() {
        val silent = fresh.copy(voiceVerbosity = VoiceVerbosity.NONE)
        for (profile in RidingProfile.entries) {
            assertEquals(VoiceVerbosity.NONE, silent.with(profile).voiceVerbosity)
            assertFalse(VOICE in RidingProfilePolicy.changes(silent, profile, all))
            assertTrue("and it is said", VOICE in RidingProfilePolicy.kept(silent, profile, all))
        }
    }

    /** What the rider was not shown, they did not accept. */
    @Test
    fun aSettingThatIsNotOfferedIsNotChanged() {
        val offered = all - AUTO_OPEN
        assertEquals(listOf(VOICE), RidingProfilePolicy.changes(fresh, MOUNT, offered))
        assertFalse(fresh.with(MOUNT, offered).autoOpenRiding)
        assertEquals("until it is", listOf(AUTO_OPEN), RidingProfilePolicy.changes(fresh.with(MOUNT, offered), MOUNT, all))
    }

    @Test
    fun choosingNoneChangesNoValue() {
        val mount = fresh.with(MOUNT)
        assertEquals(mount.copy(ridingProfile = null), mount.with(null))
        assertEquals(emptyList<RidingSetting>(), RidingProfilePolicy.changes(mount, null, all))
    }

    @Test
    fun theQuestionIsAskedOnceAndAfterTheIntroduction() {
        assertFalse(RidingProfilePolicy.asks(AppSettings(), all))
        assertTrue(RidingProfilePolicy.asks(fresh, all))
        assertFalse("answered", RidingProfilePolicy.asks(fresh.with(POCKET), all))
        assertFalse("skipped", RidingProfilePolicy.asks(fresh.with(null), all))
        assertFalse("brought by a backup", RidingProfilePolicy.asks(fresh.copy(ridingProfile = MOUNT, autoOpenOffered = true), all))
    }

    @Test
    fun whoAcceptedAProfileWithoutSeeingTheAutomaticOpeningIsOfferedItOnce() {
        val unseen = all - AUTO_OPEN
        val accepted = fresh.with(MOUNT, unseen)
        assertFalse("not yet", RidingProfilePolicy.asks(accepted, unseen))
        assertTrue(RidingProfilePolicy.asks(accepted, all))
        assertFalse("taken", RidingProfilePolicy.asks(accepted.with(MOUNT), all))

        val declined = RidingProfilePolicy.skip(accepted, all)
        assertFalse(RidingProfilePolicy.asks(declined, all))
        assertEquals("and the profile stays", accepted.copy(autoOpenOffered = true), declined)
    }

    @Test
    fun itIsNotOfferedToWhoHasNothingToGainFromIt() {
        val unseen = all - AUTO_OPEN
        assertFalse("in a pocket", RidingProfilePolicy.asks(fresh.with(POCKET, unseen), all))
        assertFalse("no profile", RidingProfilePolicy.asks(RidingProfilePolicy.skip(fresh, unseen), all))
        val own = fresh.with(MOUNT, unseen).byHand { it.copy(autoOpenRiding = true) }.byHand { it.copy(autoOpenRiding = false) }
        assertFalse("already decided", RidingProfilePolicy.asks(own, all))
    }

    @Test
    fun skippingTheQuestionChangesNoValue() {
        assertEquals(fresh.copy(ridingProfileAsked = true, autoOpenOffered = true), RidingProfilePolicy.skip(fresh, all))
    }

    @Test
    fun everythingSavedBeforeProfilesIsTheRiders() {
        val old = fresh.copy(manualRidingSettings = RidingProfilePolicy.BEFORE_PROFILES)
        assertEquals(old.copy(ridingProfile = POCKET, ridingProfileAsked = true, autoOpenOffered = true), old.with(POCKET))
    }
}
