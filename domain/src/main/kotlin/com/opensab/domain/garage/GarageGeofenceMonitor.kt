package com.opensab.domain.garage

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM proximity monitor that detects when a rider *approaches* a configured [GarageGeofence].
 *
 * Anti-spam invariants:
 * - If the first fix of a session is already inside the fence (e.g. starting the bike inside the
 *   garage), it arms only after the rider leaves by at least [exitHysteresisMeters].
 * - After firing a prompt for an action, it will not fire again until the rider both exits beyond
 *   `radius + exitHysteresisMeters` and at least [cooldownMillis] have elapsed.
 */
class GarageGeofenceMonitor(
    private val exitHysteresisMeters: Double = DEFAULT_EXIT_HYSTERESIS_METERS,
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MILLIS,
) {
    private enum class Presence { UNKNOWN, OUTSIDE, INSIDE }

    private val presenceByAction = mutableMapOf<String, Presence>()
    private val lastTriggeredAt = mutableMapOf<String, Long>()

    fun reset() {
        presenceByAction.clear()
        lastTriggeredAt.clear()
    }

    /**
     * Evaluates a new GNSS position against [actions] and returns the first action whose geofence
     * was just entered from outside, or `null` if none should prompt.
     */
    fun onLocation(
        latitude: Double,
        longitude: Double,
        nowMillis: Long,
        actions: List<GarageAction>,
    ): GarageAction? {
        var triggered: GarageAction? = null
        val activeIds = actions.mapTo(HashSet()) { it.id }
        presenceByAction.keys.retainAll(activeIds)

        for (action in actions) {
            val fence = action.geofence ?: continue
            val radius = fence.effectiveRadiusMeters()
            val distance = haversineMeters(latitude, longitude, fence.latitude, fence.longitude)
            val previous = presenceByAction[action.id] ?: Presence.UNKNOWN

            when (previous) {
                Presence.UNKNOWN -> {
                    presenceByAction[action.id] = if (distance <= radius) Presence.INSIDE else Presence.OUTSIDE
                }
                Presence.OUTSIDE -> {
                    if (distance <= radius) {
                        presenceByAction[action.id] = Presence.INSIDE
                        val last = lastTriggeredAt[action.id]
                        if (triggered == null && (last == null || nowMillis - last >= cooldownMillis)) {
                            lastTriggeredAt[action.id] = nowMillis
                            triggered = action
                        }
                    }
                }
                Presence.INSIDE -> {
                    if (distance >= radius + exitHysteresisMeters) {
                        presenceByAction[action.id] = Presence.OUTSIDE
                    }
                }
            }
        }
        return triggered
    }

    /** True once the position is beyond the exit margin of [action]'s geofence. */
    fun isOutside(latitude: Double, longitude: Double, action: GarageAction): Boolean {
        val fence = action.geofence ?: return false
        return haversineMeters(latitude, longitude, fence.latitude, fence.longitude) >=
            fence.effectiveRadiusMeters() + exitHysteresisMeters
    }

    private fun GarageGeofence.effectiveRadiusMeters(): Double =
        radiusMeters.coerceIn(GarageGeofence.MIN_RADIUS_METERS, GarageGeofence.MAX_RADIUS_METERS).toDouble()

    companion object {
        const val DEFAULT_EXIT_HYSTERESIS_METERS = 100.0
        const val DEFAULT_COOLDOWN_MILLIS = 5L * 60L * 1_000L
        private const val EARTH_RADIUS_METERS = 6_371_000.0

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return EARTH_RADIUS_METERS * c
        }
    }
}
