package com.opensab.app.source.text

import com.opensab.app.ui.rides.RideFormat
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.settings.RideDistanceUnit
import java.util.Locale

/**
 * The same figures as on the phone, in the language of the cluster. [locale] is asked every time, as
 * the rider can change it during a ride.
 */
class ResourceRideFigures(private val locale: () -> Locale) : RideFigures {

    override fun distance(meters: Double, unit: RideDistanceUnit): String =
        RideFormat.distance(meters, unit, locale()).withPlainSpaces()

    override fun clock(millis: Long): String = RideFormat.clock(millis)

    override fun speed(metersPerSecond: Double, unit: RideDistanceUnit): String =
        RideFormat.speed(metersPerSecond, unit, locale()).withPlainSpaces()

    private fun String.withPlainSpaces(): String = map { if (it in NO_BREAK_SPACES) ' ' else it }.joinToString("")

    private companion object {
        /** What groups the thousands in French and Portuguese. A segment cluster would paint `?`. */
        const val NO_BREAK_SPACES = "\u202F\u00A0"
    }
}
