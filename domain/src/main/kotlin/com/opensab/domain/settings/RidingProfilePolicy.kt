package com.opensab.domain.settings

import kotlinx.serialization.Serializable

@Serializable
enum class RidingProfile { MOUNT, POCKET }

/** What a profile proposes a value for, and nothing else. [key] is its name in the stored settings. */
enum class RidingSetting(val key: String) {
    AUTO_OPEN("autoOpenRiding"),
    SCREEN_ON("keepScreenOnWhileRiding"),
    VOICE("voiceVerbosityChoice"),
}

/**
 * What choosing a profile does to the settings. A profile only proposes: it never changes what the
 * rider set by hand, never gives a silenced voice back, and touches nothing outside [RidingSetting].
 */
object RidingProfilePolicy {

    /** Settings saved before there were profiles do not say who chose them, so all are the rider's. */
    val BEFORE_PROFILES: Set<String> = setOf(RidingSetting.SCREEN_ON.key, RidingSetting.VOICE.key)

    /** What [apply] would change, of what is [offered]: what the rider is shown before accepting. */
    fun changes(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>): List<RidingSetting> =
        if (profile == null) emptyList() else offered.filter { !isRiders(settings, it) && differs(it, settings, settings.with(it, profile)) }

    /** What [profile] proposes and [apply] leaves alone. */
    fun kept(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>): List<RidingSetting> =
        if (profile == null) emptyList() else offered.filter { isRiders(settings, it) && differs(it, settings, settings.with(it, profile)) }

    /** Null is no profile, and leaves every value as it is. */
    fun apply(settings: AppSettings, profile: RidingProfile?, offered: Collection<RidingSetting>): AppSettings =
        changes(settings, profile, offered).fold(settings) { changed, setting -> changed.with(setting, profile!!) }
            .copy(ridingProfile = profile, ridingProfileAsked = true)

    /** [after], an edit by the rider, with what it changed marked as theirs. */
    fun edited(before: AppSettings, after: AppSettings): AppSettings =
        after.copy(manualRidingSettings = after.manualRidingSettings + RidingSetting.entries.filter { differs(it, before, after) }.map { it.key })

    /** The first-run question, once and after the introduction. */
    fun asks(settings: AppSettings): Boolean =
        settings.permissionsIntroSeen && !settings.ridingProfileAsked && settings.ridingProfile == null

    private fun isRiders(settings: AppSettings, setting: RidingSetting): Boolean =
        setting.key in settings.manualRidingSettings || setting == RidingSetting.VOICE && settings.voiceVerbosity == VoiceVerbosity.NONE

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
