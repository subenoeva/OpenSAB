package com.opensab.cluster.text

import com.opensab.domain.settings.RideDistanceUnit

/** The figures of a ride as the cluster writes them. The engine does not know the rider's decimal separator. */
interface RideFigures {

    /** "12.3 km", "7,6 mi", and without decimals from 100 on: "124 km". */
    fun distance(meters: Double, unit: RideDistanceUnit): String

    /** Hours and minutes: "0:42". */
    fun clock(millis: Long): String

    /** "67 km/h", "42 mph". */
    fun speed(metersPerSecond: Double, unit: RideDistanceUnit): String
}
