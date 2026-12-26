package com.opensab.app.ui.setup

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity
import kotlinx.serialization.Serializable

/** Every setting the assistant can change, and nothing else of [AppSettings]. */
@Serializable
internal data class SetupChoices(
    val ridingProfile: RidingProfile?,
    val keepScreenOn: Boolean,
    val voice: VoiceVerbosity,
    val player: String?,
    val startsMusic: Boolean,
    val showsTurns: Boolean,
    val messages: InboundMessageMode,
    val calls: InboundCallMode,
    val detectsCrashes: Boolean,
    val contactName: String,
    val contactPhone: String,
) {
    /** Its contact stays out of the log. */
    override fun toString(): String = "SetupChoices"

    fun over(settings: AppSettings): AppSettings = settings.copy(
        ridingProfile = ridingProfile,
        keepScreenOnWhileRiding = keepScreenOn,
        voiceVerbosity = voice,
        favoriteMediaPackage = player,
        autoResumeMusicOnConnect = startsMusic,
        interceptGpsNotifications = showsTurns,
        inboundMessageMode = messages,
        inboundCallMode = calls,
        safety = settings.safety.copy(enabled = detectsCrashes, emergencyContactName = contactName, emergencyContactPhone = contactPhone),
    )

    companion object {
        fun of(settings: AppSettings) = SetupChoices(
            ridingProfile = settings.ridingProfile,
            keepScreenOn = settings.keepScreenOnWhileRiding,
            voice = settings.voiceVerbosity,
            player = settings.favoriteMediaPackage,
            startsMusic = settings.autoResumeMusicOnConnect,
            showsTurns = settings.interceptGpsNotifications,
            messages = settings.inboundMessageMode,
            calls = settings.inboundCallMode,
            detectsCrashes = settings.safety.enabled,
            contactName = settings.safety.emergencyContactName,
            contactPhone = settings.safety.emergencyContactPhone,
        )
    }
}

/** These settings, with only what differs between what was [shown] and what was [chosen]. */
internal fun AppSettings.with(shown: AppSettings, chosen: AppSettings): AppSettings = with(SetupChoices.of(shown), SetupChoices.of(chosen))

internal fun AppSettings.with(before: SetupChoices, after: SetupChoices): AppSettings {
    val now = SetupChoices.of(this)
    fun <T> pick(value: SetupChoices.() -> T): T = if (before.value() == after.value()) now.value() else after.value()
    return SetupChoices(
        ridingProfile = pick { ridingProfile },
        keepScreenOn = pick { keepScreenOn },
        voice = pick { voice },
        player = pick { player },
        startsMusic = pick { startsMusic },
        showsTurns = pick { showsTurns },
        messages = pick { messages },
        calls = pick { calls },
        detectsCrashes = pick { detectsCrashes },
        contactName = pick { contactName },
        contactPhone = pick { contactPhone },
    ).over(this)
}
