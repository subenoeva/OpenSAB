package com.opensab.app.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.ui.update.hasActionableUpdate
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideHalt
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.RideRefusal
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.hasMotorcycle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import com.opensab.app.ui.rides.LastRide
import com.opensab.app.ui.rides.LastRidePresentation
import com.opensab.domain.settings.RideDistanceUnit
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
 * screen reads itself. [setupSeen] is false until the settings are read.
 */
data class RideChipInput(
    val live: LiveRide?,
    val halted: RideHalt?,
    val enabled: Boolean,
    val unit: RideDistanceUnit,
    val setupSeen: Boolean = false,
)

/** The setup assistant, seen from outside. [isDue] is that the rider has neither finished nor closed it. */
data class SetupProgress(val isDue: Boolean = false, val isHalfway: Boolean = false)

@HiltViewModel
class MainTabsViewModel @Inject constructor(
    sabSessions: SabSessions,
    rideRecorder: RideRecorder,
    private val settingsRepository: SettingsRepository,
    appUpdateController: AppUpdateController,
    private val rideLibrary: RideLibrary,
) : ViewModel() {

    /** Whether there is a motorcycle, from the first frame: it decides the root of its tab. A cut does not change it. */
    val connected: StateFlow<Boolean> = sabSessions.state.map { it.hasMotorcycle }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sabSessions.state.value.hasMotorcycle)

    /** Rides that could not be deleted, joined or split: told from any screen, the one that asked may be gone. */
    val refusedRideEdits: StateFlow<Set<RideRefusal>> = rideLibrary.refused

    fun onRefusedRideEditsShown(told: Set<RideRefusal>) = rideLibrary.refusalsShown(told)

    val rideChip: StateFlow<RideChipInput> = combine(
        rideRecorder.live,
        rideRecorder.halted,
        settingsRepository.settingsFlow,
    ) { live, halted, settings ->
        RideChipInput(live, halted, settings.rides.enabled, settings.rides.distanceUnit, settings.setupSeen)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RideChipInput(null, null, true, RideDistanceUnit.KILOMETERS))

    /** Null while the log has no rides. */
    val lastRide: StateFlow<LastRide?> = combine(rideLibrary.rides, settingsRepository.settingsFlow) { rides, settings ->
        LastRidePresentation.of(rides, settings.rides.distanceUnit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The chip's switch: the same setting as in Settings › Ride log. */
    fun setRideLog(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateSettings { it.copy(rides = it.rides.copy(enabled = enabled)) } }
    }

    val setup: StateFlow<SetupProgress> = settingsRepository.settingsFlow.map { SetupProgress(isDue = !it.setupSeen, isHalfway = it.setupPage != null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SetupProgress())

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
}
