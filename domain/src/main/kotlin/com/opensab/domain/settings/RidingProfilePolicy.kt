package com.opensab.domain.settings

import kotlinx.serialization.Serializable

@Serializable
enum class RidingProfile { MOUNT, POCKET }

/** What a profile proposes a value for, and nothing else. */
enum class RidingSetting { AUTO_OPEN, SCREEN_ON, VOICE }

/**
 * What choosing a profile does to the settings, whoever chose the values they had. A profile only
 * proposes until it is accepted; it never gives a silenced voice back, and touches nothing outside
 * [RidingSetting].
 */
object RidingProfilePolicy {

    /** What [apply] would change, of what is [offered]: what the rider is shown before accepting. */
    fun changes(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>): List<RidingSetting> =
        if (profile == null) emptyList() else offered.filter { !isSilence(settings, it) && differs(it, settings, settings.with(it, profile)) }

    /** Whether [profile] would have the voice speak and [apply] leaves it silent, which the rider is told. */
    fun keepsSilence(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>): Boolean =
        profile != null && offered.any { isSilence(settings, it) }

    /**
     * [shown] is what the rider had in front as they accepted, which [settings] may have moved on from.
     * Only what was shown as a change is changed, and only from the value it was shown with: otherwise
     * the last thing the rider chose stands. Null is no profile, and leaves every value as it is.
     */
    fun apply(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>, shown: AppSettings): AppSettings =
        changes(shown, profile, offered)
            .filter { !isSilence(settings, it) && !differs(it, settings, shown) }
            .fold(settings) { changed, setting -> changed.with(setting, profile!!) }
            .copy(ridingProfile = profile).let { skip(it, offered) }

    /** The question put aside: the profile and every value stay, and it is not asked again. */
    fun skip(settings: AppSettings, offered: Collection<RidingSetting>): AppSettings =
        settings.copy(ridingProfileAsked = true, autoOpenOffered = settings.autoOpenOffered || RidingSetting.AUTO_OPEN in offered)

    /**
     * The first-run question, once and after the introduction. It comes back once for whoever accepted a
     * profile when it could not say that riding mode opens by itself, if that would change anything.
     */
    fun asks(settings: AppSettings, offered: Collection<RidingSetting>): Boolean = settings.permissionsIntroSeen && when (settings.ridingProfile) {
        null -> !settings.ridingProfileAsked
        else -> !settings.autoOpenOffered && RidingSetting.AUTO_OPEN in changes(settings, settings.ridingProfile, offered)
    }

    private fun isSilence(settings: AppSettings, setting: RidingSetting): Boolean =
        setting == RidingSetting.VOICE && settings.voiceVerbosity == VoiceVerbosity.NONE

    private fun AppSettings.with(setting: RidingSetting, profile: RidingProfile): AppSettings {
        val mounted = profile == RidingProfile.MOUNT
        return when (setting) {
            RidingSetting.AUTO_OPEN -> copy(autoOpenRiding = mounted)
            RidingSetting.SCREEN_ON -> copy(keepScreenOnWhileRiding = mounted)
            RidingSetting.VOICE -> copy(voiceVerbosity = if (mounted) VoiceVerbosity.STANDARD else VoiceVerbosity.ADVANCED)
        }
    }

    private fun differs(setting: RidingSetting, a: AppSettings, b: AppSettings): Boolean = when (setting) {
        RidingSetting.AUTO_OPEN -> a.autoOpenRiding != b.autoOpenRiding
        RidingSetting.SCREEN_ON -> a.keepScreenOnWhileRiding != b.keepScreenOnWhileRiding
        RidingSetting.VOICE -> a.voiceVerbosity != b.voiceVerbosity
    }
}
