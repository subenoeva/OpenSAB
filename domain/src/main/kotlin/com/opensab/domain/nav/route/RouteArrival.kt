package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

/**
 * Whether the route is over. Progress never waits for this: when in doubt the route stays open,
 * telling the distance to its end, and the rider or the end of the session closes it.
 */
internal class RouteArrival(private val end: LatLon) {

    var finished = false
        private set

    private var inARow = 0

    /** The last fix the receiver did not call still: what a parked phone wanders from there is not riding. */
    private var ridden: Fix? = null

    /** @param due on the last leg, after riding most of the route. */
    fun onFix(fix: Fix, due: Boolean) {
        if (fix.speedMps == null || fix.speedMps >= STILL_MPS) ridden = fix
        inARow = if (due && isAtEnd(fix) && ridden?.let(::isAtEnd) == true) inARow + 1 else 0
        if (inARow >= FIXES) finished = true
    }

    private fun isAtEnd(fix: Fix): Boolean =
        GeoMath.haversineMeters(fix.position, end) + (fix.horizontalAccuracyMeters ?: AT_END_METERS) <= AT_END_METERS

    companion object {
        /** Of the route, by its own length. */
        const val MOST = 0.6
        private const val FIXES = 3
        private const val AT_END_METERS = 15.0
        private const val STILL_MPS = 0.5
    }
}
