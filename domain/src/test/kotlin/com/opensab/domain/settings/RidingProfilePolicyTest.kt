package com.opensab.domain.settings

import com.opensab.domain.settings.RidingProfile.MOUNT
import com.opensab.domain.settings.RidingProfile.POCKET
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

    private fun AppSettings.with(profile: RidingProfile?) = RidingProfilePolicy.apply(this, profile, shown = this)
    private fun AppSettings.values() = keepScreenOnWhileRiding to voiceVerbosity

    @Test
    fun eachProfileProposesItsOwnAndCanBeSwitched() {
        val mount = fresh.with(MOUNT)
        assertEquals(true to VoiceVerbosity.STANDARD, mount.values())
        val pocket = mount.with(POCKET)
        assertEquals(false to VoiceVerbosity.ADVANCED, pocket.values())
        assertEquals(POCKET, pocket.ridingProfile)
        assertEquals("again", mount, pocket.with(MOUNT))
    }

    @Test
    fun aProfileTouchesNothingElse() {
        val own = fresh.copy(autoConnect = false, showOnLockScreen = false, soundCuesEnabled = false)
        for (profile in RidingProfile.entries) {
            val after = own.with(profile)
            val rest = after.copy(
                keepScreenOnWhileRiding = own.keepScreenOnWhileRiding, voiceVerbosity = own.voiceVerbosity,
                ridingProfile = null, ridingProfileAsked = false,
            )
            assertEquals(own, rest)
        }
    }

    @Test
    fun whatIsShownIsWhatChanges() {
        assertEquals(listOf(VOICE), RidingProfilePolicy.changes(fresh, MOUNT))
        assertEquals(listOf(SCREEN_ON), RidingProfilePolicy.changes(fresh, POCKET))
        assertEquals("nothing left to change", emptyList<RidingSetting>(), RidingProfilePolicy.changes(fresh.with(MOUNT), MOUNT))
    }

    /** Settings saved by an earlier version say what the rider had set by hand, which used to shield it. */
    @Test
    fun aProfileAlsoChangesWhatWasSetByHand() {
        val saved = Json { ignoreUnknownKeys = true }.decodeFromString<AppSettings>(
            """{"permissionsIntroSeen":true,"autoOpenRiding":false,"keepScreenOnWhileRiding":false,"voiceVerbosityChoice":"ADVANCED",
                "manualRidingSettings":["autoOpenRiding","keepScreenOnWhileRiding","voiceVerbosityChoice"]}""",
        )
        assertEquals("and it is shown", all, RidingProfilePolicy.changes(saved, MOUNT))
        val mount = saved.with(MOUNT)
        assertEquals(true to VoiceVerbosity.STANDARD, mount.values())
        assertEquals(false to VoiceVerbosity.ADVANCED, mount.with(POCKET).values())
    }

    @Test
    fun onlyWhatWasShownChangesAndOnlyFromTheValueShown() {
        fun AppSettings.accept(profile: RidingProfile, shown: AppSettings) = RidingProfilePolicy.apply(this, profile, shown)

        val mount = fresh.with(MOUNT)
        val off = mount.copy(keepScreenOnWhileRiding = false)
        assertEquals("nothing was shown to change", off, off.accept(MOUNT, shown = mount))

        val moved = mount.copy(keepScreenOnWhileRiding = false, voiceVerbosity = VoiceVerbosity.ADVANCED)
        val after = mount.copy(voiceVerbosity = VoiceVerbosity.STANDARD).accept(MOUNT, shown = moved)
        assertEquals("already as the rider wants them", mount, after)

        val pocket = mount.copy(voiceVerbosity = VoiceVerbosity.NONE).accept(POCKET, shown = mount)
        assertEquals("silenced since", false to VoiceVerbosity.NONE, pocket.values())
        assertEquals("speaking since", VoiceVerbosity.STANDARD, mount.accept(POCKET, shown = mount.copy(voiceVerbosity = VoiceVerbosity.NONE)).voiceVerbosity)
    }

    @Test
    fun aSilencedVoiceIsNeverTurnedOn() {
        assertFalse("nothing to say", RidingProfilePolicy.keepsSilence(fresh, POCKET))
        val silent = fresh.copy(voiceVerbosity = VoiceVerbosity.NONE)
        for (profile in RidingProfile.entries) {
            assertEquals(VoiceVerbosity.NONE, silent.with(profile).voiceVerbosity)
            assertFalse(VOICE in RidingProfilePolicy.changes(silent, profile))
            assertTrue("and it is said", RidingProfilePolicy.keepsSilence(silent, profile))
        }
    }

    @Test
    fun choosingNoneChangesNoValue() {
        val mount = fresh.with(MOUNT)
        assertEquals(mount.copy(ridingProfile = null), mount.with(null))
        assertEquals(emptyList<RidingSetting>(), RidingProfilePolicy.changes(mount, null))
    }

    @Test
    fun theQuestionIsAskedOnceAndAfterTheIntroduction() {
        assertFalse(RidingProfilePolicy.asks(AppSettings()))
        assertTrue(RidingProfilePolicy.asks(fresh))
        assertFalse("answered", RidingProfilePolicy.asks(fresh.with(POCKET)))
        assertFalse("skipped", RidingProfilePolicy.asks(fresh.with(null)))
        assertFalse("brought by a backup", RidingProfilePolicy.asks(fresh.copy(ridingProfile = MOUNT)))
    }

    /** An earlier version could open a screen by itself. What it saved about that is read and says nothing. */
    @Test
    fun whatWasSavedAboutOpeningByItselfIsIgnored() {
        val before = Json { ignoreUnknownKeys = true }.decodeFromString<AppSettings>(
            """{"permissionsIntroSeen":true,"ridingProfile":"MOUNT","autoOpenRiding":true,"autoOpenOffered":false,"voiceVerbosityChoice":"STANDARD"}""",
        )
        assertEquals(fresh.copy(ridingProfile = MOUNT, voiceVerbosity = VoiceVerbosity.STANDARD), before)
        assertFalse("nor is there anything to ask again", RidingProfilePolicy.asks(before))
    }

    @Test
    fun skippingTheQuestionChangesNoValue() {
        assertEquals(fresh.copy(ridingProfileAsked = true), RidingProfilePolicy.skip(fresh))
    }
}
