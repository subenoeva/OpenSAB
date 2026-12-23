package com.opensab.domain.settings

import com.opensab.domain.settings.RidingProfile.MOUNT
import com.opensab.domain.settings.RidingProfile.POCKET
import com.opensab.domain.settings.RidingSetting.AUTO_OPEN
import com.opensab.domain.settings.RidingSetting.SCREEN_ON
import com.opensab.domain.settings.RidingSetting.VOICE
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RidingProfilePolicyTest {

    private val all = RidingSetting.entries
    private val fresh = AppSettings(permissionsIntroSeen = true)

    private fun AppSettings.with(profile: RidingProfile?, offered: Collection<RidingSetting> = all) = RidingProfilePolicy.apply(this, profile, offered, shown = this)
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

    /** Settings saved by an earlier version say what the rider had set by hand, which used to shield it. */
    @Test
    fun aProfileAlsoChangesWhatWasSetByHand() {
        val saved = Json { ignoreUnknownKeys = true }.decodeFromString<AppSettings>(
            """{"permissionsIntroSeen":true,"autoOpenRiding":false,"keepScreenOnWhileRiding":false,"voiceVerbosityChoice":"ADVANCED",
                "manualRidingSettings":["autoOpenRiding","keepScreenOnWhileRiding","voiceVerbosityChoice"]}""",
        )
        assertEquals("and it is shown", all, RidingProfilePolicy.changes(saved, MOUNT, all))
        val mount = saved.with(MOUNT)
        assertEquals(Triple(true, true, VoiceVerbosity.STANDARD), mount.values())
        assertEquals(Triple(false, false, VoiceVerbosity.ADVANCED), mount.with(POCKET).values())
    }

    @Test
    fun onlyWhatWasShownChangesAndOnlyFromTheValueShown() {
        fun AppSettings.accept(profile: RidingProfile, shown: AppSettings) = RidingProfilePolicy.apply(this, profile, all, shown)

        val mount = fresh.with(MOUNT)
        val off = mount.copy(autoOpenRiding = false)
        assertEquals("nothing was shown to change", off, off.accept(MOUNT, shown = mount))

        val moved = mount.copy(keepScreenOnWhileRiding = false, voiceVerbosity = VoiceVerbosity.ADVANCED)
        val after = mount.copy(voiceVerbosity = VoiceVerbosity.STANDARD).accept(MOUNT, shown = moved)
        assertEquals("already as the rider wants them", mount, after)

        val pocket = mount.copy(voiceVerbosity = VoiceVerbosity.NONE).accept(POCKET, shown = mount)
        assertEquals("silenced since", Triple(false, false, VoiceVerbosity.NONE), pocket.values())
        assertEquals("speaking since", VoiceVerbosity.STANDARD, mount.accept(POCKET, shown = mount.copy(voiceVerbosity = VoiceVerbosity.NONE)).voiceVerbosity)
    }

    @Test
    fun aSilencedVoiceIsNeverTurnedOn() {
        assertFalse("nothing to say", RidingProfilePolicy.keepsSilence(fresh, POCKET, all))
        val silent = fresh.copy(voiceVerbosity = VoiceVerbosity.NONE)
        for (profile in RidingProfile.entries) {
            assertEquals(VoiceVerbosity.NONE, silent.with(profile).voiceVerbosity)
            assertFalse(VOICE in RidingProfilePolicy.changes(silent, profile, all))
            assertTrue("and it is said", RidingProfilePolicy.keepsSilence(silent, profile, all))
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
        val own = fresh.with(MOUNT, unseen).copy(autoOpenOffered = true)
        assertFalse("already decided", RidingProfilePolicy.asks(own, all))
    }

    @Test
    fun skippingTheQuestionChangesNoValue() {
        assertEquals(fresh.copy(ridingProfileAsked = true, autoOpenOffered = true), RidingProfilePolicy.skip(fresh, all))
    }
}
