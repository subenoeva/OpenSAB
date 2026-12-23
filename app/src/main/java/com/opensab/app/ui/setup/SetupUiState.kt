package com.opensab.app.ui.setup

import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity

/** @param assistant null until the settings are read. */
internal data class SetupUiState(
    val assistant: SetupState? = null,
    val players: List<MediaAppInfo> = emptyList(),
)

internal sealed interface SetupUiIntent {
    /** The screen is up: it goes on where it was, or starts. */
    data object Open : SetupUiIntent

    /** Permissions may have changed outside the app. */
    data object Refresh : SetupUiIntent
    data class Edit(val change: (AppSettings) -> AppSettings) : SetupUiIntent
    data class ChooseProfile(val profile: RidingProfile) : SetupUiIntent
    data class ChooseVoice(val voice: VoiceVerbosity) : SetupUiIntent

    /** From [page], so that the second of two quick taps skips nothing. */
    data class Next(val page: Int) : SetupUiIntent

    /** From the welcome it leaves the assistant for good. */
    data class Back(val page: Int) : SetupUiIntent
    data class GoTo(val step: SetupStep) : SetupUiIntent
    data class Ask(val ask: SetupAsk) : SetupUiIntent

    /** Android answered, or its screen was left. [isBlocked] is that it will not show the dialog again. */
    data class Answered(val isBlocked: Boolean) : SetupUiIntent

    /** Left for later: it will not come up by itself, and goes on from here when it is opened again. */
    data object Pause : SetupUiIntent
    data object Finish : SetupUiIntent
    data object SeePermissions : SetupUiIntent
}

internal sealed interface SetupUiEvent {
    data class RequestRuntime(val permissions: List<String>) : SetupUiEvent
    data class OpenSystemScreen(val id: PermissionId) : SetupUiEvent

    /** Where a permission can still be granted once Android stops asking. */
    data object OpenAppSettings : SetupUiEvent
    data object NavigateToPermissions : SetupUiEvent
    data object Leave : SetupUiEvent
}
