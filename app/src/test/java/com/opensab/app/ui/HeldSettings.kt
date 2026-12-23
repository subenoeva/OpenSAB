package com.opensab.app.ui

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow

/** Settings that can be written while the screens have not heard of it yet. */
class HeldSettings(private var stored: AppSettings) : SettingsRepository {
    private var held = false
    override val settingsFlow = MutableStateFlow(stored)

    fun hold() {
        held = true
    }

    fun release() {
        held = false
        settingsFlow.value = stored
    }

    override suspend fun getSettings(): AppSettings = stored

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        stored = transform(stored)
        if (!held) settingsFlow.value = stored
    }

    override suspend fun resetToDefaults() = updateSettings { AppSettings() }
}
