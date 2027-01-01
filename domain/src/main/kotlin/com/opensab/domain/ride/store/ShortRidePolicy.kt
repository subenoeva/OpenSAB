package com.opensab.domain.ride.store

/** What the settings on disk say right now about short rides. */
sealed interface ShortRidePolicy {
    data object KeepAll : ShortRidePolicy

    /** A restore is under way or was cut: these settings may still be undone. Nothing is deleted. */
    data object Unsettled : ShortRidePolicy

    data class AtLeast(val minimumMeters: Double, val joinWindowMillis: Long) : ShortRidePolicy
}
