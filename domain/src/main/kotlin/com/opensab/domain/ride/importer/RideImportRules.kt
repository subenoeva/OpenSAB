package com.opensab.domain.ride.importer

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.metrics.Distance

/**
 * What a ride has to look like before the store measures it. The metrics trust the recorder: time
 * goes forwards and a kilometre is a kilometre. A crafted track that breaks that costs minutes or
 * all the memory, so it stops here.
 */
object RideImportRules {

    /** 83 hours at one fix per second. */
    const val MAX_FIXES = 300_000
    const val MAX_SEGMENTS = 1_000
    const val MAX_DISTANCE_METERS = 50_000_000.0
    const val FUTURE_MARGIN_MILLIS = 86_400_000L

    /** 1990-01-01: before any GPS track. */
    const val EARLIEST_MILLIS = 631_152_000_000L

    private const val DENSITY_FIXES = 500
    private const val DENSITY_MILLIS = 10_000L

    fun accepts(segments: List<List<Fix>>, nowMillis: Long): Boolean {
        if (segments.isEmpty() || segments.size > MAX_SEGMENTS || segments.any { it.isEmpty() }) return false
        if (segments.sumOf { it.size } > MAX_FIXES) return false
        val fixes = segments.flatten()
        val times = EARLIEST_MILLIS..nowMillis + FUTURE_MARGIN_MILLIS
        if (fixes.any { it.timeMillis !in times || it.latitude !in -90.0..90.0 || it.longitude !in -180.0..180.0 }) return false
        if (fixes.indices.any { it > 0 && fixes[it].timeMillis < fixes[it - 1].timeMillis }) return false
        if (fixes.indices.any { it >= DENSITY_FIXES && fixes[it].timeMillis - fixes[it - DENSITY_FIXES].timeMillis < DENSITY_MILLIS }) return false
        return Distance.rideMeters(segments) <= MAX_DISTANCE_METERS
    }
}
