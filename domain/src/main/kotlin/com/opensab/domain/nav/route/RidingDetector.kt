package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.Fix

/**
 * Whether the rider is really moving. A position alone does not say: that of a parked phone wanders
 * for minutes, farther than a short leg.
 *
 * The receiver's speed decides when there is one. Without it, the rider moves when the ground covered
 * is more than both readings may be wrong by, at [MOVING_MPS] or more: a slow drift covers any
 * distance, but never that fast.
 */
internal class RidingDetector {

    private var from: Fix? = null
    private var moving = false

    fun isRiding(fix: Fix): Boolean {
        val speed = fix.speedMps
        if (speed != null) {
            from = null
            moving = speed >= MOVING_MPS
            return moving
        }
        val start = from
        if (start == null) {
            from = fix
            return moving
        }
        val doubt = accuracy(start) + accuracy(fix)
        val covered = GeoMath.haversineMeters(start.position, fix.position)
        val seconds = (fix.timeMillis - start.timeMillis) / 1_000.0
        if (covered > doubt || seconds * MOVING_MPS > doubt) {
            moving = covered > doubt && covered >= seconds * MOVING_MPS
            from = fix
        }
        return moving
    }

    private fun accuracy(fix: Fix): Double = fix.horizontalAccuracyMeters ?: UNKNOWN_ACCURACY_METERS

    private companion object {
        const val MOVING_MPS = 1.0
        const val UNKNOWN_ACCURACY_METERS = 15.0
    }
}
