package com.opensab.app.ui.rides

import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideMinimumDistance
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToLong

/** Numbers as the rider reads them: their decimal separator, the log's unit. Pure. */
object RideFormat {

    fun distance(meters: Double, unit: RideDistanceUnit, locale: Locale): String {
        val value = RideUnits.distance(meters, unit)
        val format = NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = if (value >= 100) 0 else 1
            minimumFractionDigits = if (value >= 100) 0 else 1
        }
        return "${format.format(value)} ${unit.short}"
    }

    /** The shortest ride to save, always a round figure. */
    fun minimum(minimum: RideMinimumDistance, unit: RideDistanceUnit): String = "${minimum.inUnit(unit)} ${unit.short}"

    fun speed(metersPerSecond: Double, unit: RideDistanceUnit, locale: Locale): String {
        val format = NumberFormat.getIntegerInstance(locale)
        return "${format.format(RideUnits.speed(metersPerSecond, unit).roundToLong())} ${unit.speedShort}"
    }

    fun meters(value: Double, locale: Locale): String = "${NumberFormat.getIntegerInstance(locale).format(value.roundToLong())} m"

    /** A climb or a descent: the sign follows the metres as shown, so nothing reads "+0 m". */
    fun signedMeters(value: Double, locale: Locale): String {
        val rounded = value.roundToLong()
        return (if (rounded > 0) "+" else "") + meters(rounded.toDouble(), locale)
    }

    /** When a ride starts, as the rider's locale writes a date and a time. */
    fun dateTime(millis: Long, zone: ZoneId, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
            .format(Instant.ofEpochMilli(millis).atZone(zone))

    /** A ride's name on screen: its title, or when it started. */
    fun rideName(ride: RideDocument, zone: ZoneId, locale: Locale): String =
        ride.title?.takeIf(String::isNotBlank) ?: dateTime(ride.summary?.startMillis ?: 0L, zone, locale)

    fun duration(millis: Long): String {
        val minutes = millis / 60_000
        val hours = minutes / 60
        return if (hours > 0) "$hours h ${minutes % 60} min" else "$minutes min"
    }

    /** A split's time, minutes and seconds: "2:47". */
    fun pace(millis: Long): String {
        val seconds = millis / 1_000
        return "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
    }

    fun clock(millis: Long): String {
        val minutes = millis / 60_000
        return "%d:%02d".format(Locale.ROOT, minutes / 60, minutes % 60)
    }

    val RideDistanceUnit.short: String
        get() = if (this == RideDistanceUnit.MILES) "mi" else "km"

    val RideDistanceUnit.speedShort: String
        get() = if (this == RideDistanceUnit.MILES) "mph" else "km/h"
}
