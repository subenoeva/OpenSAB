package com.opensab.app.ui.navigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.ui.update.hasActionableUpdate
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.RideRefusal
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import com.opensab.app.ui.rides.LastRide
import com.opensab.app.ui.rides.LastRidePresentation
import com.opensab.app.ui.riding.RidingCoordinator
import com.opensab.app.ui.riding.RidingModeAccess
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.launch

/** The dots on the tabs: a link dot on the bike while a session lives, a red one on rides while recording, and a primary dot on Settings when an update is ready. */
data class TabBadges(
    val linked: Boolean,
    val recording: Boolean,
    val updateAvailable: Boolean = false,
) {
    companion object {
        fun of(session: SabSessionState, live: LiveRide?, updateAvailable: Boolean): TabBadges =
            of(session is SabSessionState.Connected, live, updateAvailable && session !is SabSessionState.Connecting)

        fun of(connected: Boolean, live: LiveRide?, updateAvailable: Boolean = false): TabBadges =
            TabBadges(
                linked = connected,
                recording = live?.status == LiveRideStatus.RECORDING,
                updateAvailable = updateAvailable && !connected,
            )
    }
}

/**
 * What the live screen's ride chip and the precise-location prompts need, besides the permission the
 * screen reads itself. [introSeen] is false until the settings are read.
 */
data class RideChipInput(val live: LiveRide?, val enabled: Boolean, val unit: RideDistanceUnit, val introSeen: Boolean = false)

@HiltViewModel
class MainTabsViewModel @Inject constructor(
    sabSessions: SabSessions,
    rideRecorder: RideRecorder,
    private val settingsRepository: SettingsRepository,
    appUpdateController: AppUpdateController,
    private val rideLibrary: RideLibrary,
    val ridingCoordinator: RidingCoordinator,
    savedState: SavedStateHandle,
) : ViewModel() {

    init {
        ridingCoordinator.resumeFrom(savedState[RIDING_SESSION])
        viewModelScope.launch { ridingCoordinator.sessionMark.collect { savedState[RIDING_SESSION] = it } }
    }

    /** Whether there is a motorcycle, from the first frame: it decides the root of its tab. */
    val connected: StateFlow<Boolean> = sabSessions.state.map { it is SabSessionState.Connected }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sabSessions.state.value is SabSessionState.Connected)

    /** Rides that could not be deleted, joined or split: told from any screen, the one that asked may be gone. */
    val refusedRideEdits: StateFlow<Set<RideRefusal>> = rideLibrary.refused

    fun onRefusedRideEditsShown(told: Set<RideRefusal>) = rideLibrary.refusalsShown(told)

    val rideChip: StateFlow<RideChipInput> = combine(rideRecorder.live, settingsRepository.settingsFlow) { live, settings ->
        RideChipInput(live, settings.rides.enabled, settings.rides.distanceUnit, settings.permissionsIntroSeen)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RideChipInput(null, true, RideDistanceUnit.KILOMETERS))

    /** Null while the log has no rides. */
    val lastRide: StateFlow<LastRide?> = combine(rideLibrary.rides, settingsRepository.settingsFlow) { rides, settings ->
        LastRidePresentation.of(rides, settings.rides.distanceUnit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The chip's switch: the same setting as in Settings › Ride log. */
    fun setRideLog(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateSettings { it.copy(rides = it.rides.copy(enabled = enabled)) } }
    }

    /** The settings the question about the riding profile is asked with, or null when it is not. */
    val profileQuestion: StateFlow<AppSettings?> = settingsRepository.settingsFlow.map { settings -> settings.takeIf { RidingProfilePolicy.asks(it, RidingModeAccess.settings) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun skipProfileQuestion() {
        viewModelScope.launch { settingsRepository.updateSettings { RidingProfilePolicy.skip(it, RidingModeAccess.settings) } }
    }

    /** [shown] is the settings whose changes were on screen as the rider accepted. */
    fun acceptProfile(profile: RidingProfile?, shown: AppSettings) {
        val offered = RidingModeAccess.settings
        viewModelScope.launch {
            settingsRepository.updateSettings {
                RidingProfilePolicy.apply(it, profile, offered, shown)
            }
        }
    }

    val badges: StateFlow<TabBadges> = combine(
        sabSessions.state,
        rideRecorder.live,
        appUpdateController.state,
    ) { session, live, update ->
        TabBadges.of(
            session = session,
            live = live,
            updateAvailable = update.hasActionableUpdate(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TabBadges(linked = false, recording = false))

    private companion object {
        const val RIDING_SESSION = "ridingSession"
    }
}
