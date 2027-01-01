package com.opensab.domain.ride.store

import com.opensab.domain.settings.SettingsRepository
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException

/** What the settings on disk say right now about short rides. */
sealed interface ShortRidePolicy {
    data object KeepAll : ShortRidePolicy

    /** A restore is under way or was cut: these settings may still be undone. Nothing is deleted. */
    data object Unsettled : ShortRidePolicy

    data class AtLeast(val minimumMeters: Double, val joinWindowMillis: Long) : ShortRidePolicy
}

/** Reads the settings on disk each time. [restoring] is looked at on both sides, as a restore can begin in between. */
fun shortRidePolicy(settings: SettingsRepository, restoring: () -> Boolean): suspend () -> ShortRidePolicy = {
    try {
        val rides = if (restoring()) null else settings.getSettings().rides
        when {
            rides == null || restoring() -> ShortRidePolicy.Unsettled
            rides.minimumMeters > 0 -> ShortRidePolicy.AtLeast(rides.minimumMeters, rides.mergeWindowMillis)
            else -> ShortRidePolicy.KeepAll
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("The shortest ride to save cannot be read: %s", e.javaClass.simpleName)
        ShortRidePolicy.Unsettled
    }
}
