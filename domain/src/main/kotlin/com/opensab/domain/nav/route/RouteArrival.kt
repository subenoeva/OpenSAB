package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

/** Whether the rider is at the end now. It closes nothing: the next fix away from there says no again. */
internal class RouteArrival(private val end: LatLon) {

    private var inARow = 0

    fun isThere(fix: Fix): Boolean {
        val farthest = GeoMath.haversineMeters(fix.position, end) + (fix.horizontalAccuracyMeters ?: AT_END_METERS)
        inARow = if (farthest <= AT_END_METERS) inARow + 1 else 0
        return inARow >= FIXES
    }

    private companion object {
        const val FIXES = 3
        const val AT_END_METERS = 15.0
    }
}
