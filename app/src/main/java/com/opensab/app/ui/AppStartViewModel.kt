package com.opensab.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.setup.SetupMoment
import com.opensab.domain.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Which screen the app opens on. Not a `BaseViewModel`: no intents, no events, no screen.
 *
 * The flag is read **once per activity and never observed**: the assistant writes it itself. Where it
 * could not come up, because there was a motorcycle or a call, it waits for the next time.
 */
@HiltViewModel
class AppStartViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val setupMoment: SetupMoment
) : ViewModel() {

    private val _startRoute = MutableStateFlow<AppRoute?>(null)

    /**
     * `null` means "I do not know yet", and it is the honest first answer: reading DataStore is
     * asynchronous. `OpenSabApp` paints the theme's background for that frame instead of composing
     * `NavDisplay` with a guess and correcting it, which would flash the scan screen on every
     * first run.
     */
    val startRoute: StateFlow<AppRoute?> = _startRoute.asStateFlow()

    /**
     * Whether an assistant that was open when the process ended may come back by itself. It is asked
     * once, like [startRoute] and before it: from then on, the one on screen is there by choice.
     */
    var restoresSetup: Boolean = true
        private set

    /** What was open is back, or put aside: a rotation later on restores whatever there is. */
    fun onNavigationRestored() {
        restoresSetup = true
    }

    init {
        viewModelScope.launch {
            val setupSeen = settingsRepository.getSettings().setupSeen
            val isQuiet = setupMoment.isQuiet()
            restoresSetup = isQuiet
            _startRoute.value = if (!setupSeen && isQuiet) AppRoute.Setup else AppRoute.Scan
        }
    }
}
