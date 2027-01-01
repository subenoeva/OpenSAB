package com.opensab.app.source.ride

import com.opensab.domain.ride.RideCommandSink
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Tells the ride store that the minimum has changed, whoever changed it. Only makes a kept ride show sooner. */
class ShortRideReview(
    private val settings: SettingsRepository,
    private val rides: RideCommandSink,
    private val scope: CoroutineScope,
) {

    fun start() {
        scope.launch {
            settings.settingsFlow.map { it.rides.minimumDistance }.distinctUntilChanged().collect { rides.submit(RideCommand.ReviewTrials) }
        }
    }
}
