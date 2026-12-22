package com.opensab.app.ui.maintenance

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.app.ui.rides.RideFormat.short
import com.opensab.app.ui.rides.RideUnits
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.settings.RideDistanceUnit
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToLong

@StringRes
fun MaintenanceKind.labelRes(): Int = when (this) {
    MaintenanceKind.CHAIN -> R.string.maintenance_chain
    MaintenanceKind.OIL -> R.string.maintenance_oil
    MaintenanceKind.TIRES -> R.string.maintenance_tires
    MaintenanceKind.INSPECTION -> R.string.maintenance_inspection
}

/** Whole kilometres or miles, as an odometer shows them, and back from what the rider types. Pure. */
object MaintenanceText {

    const val MAX_DISTANCE_DIGITS = 7
    const val MAX_MONTHS = 120

    fun distance(meters: Double, unit: RideDistanceUnit, locale: Locale): String =
        "${NumberFormat.getIntegerInstance(locale).format(whole(meters, unit))} ${unit.short}"

    /** What a field starts with. */
    fun field(meters: Double?, unit: RideDistanceUnit): String = meters?.let { whole(it, unit).toString() }.orEmpty()

    /**
     * The metres of a typed distance. Left as it was shown, it is [current] to the metre: opening and
     * saving never rounds what is stored. Null for an empty field.
     */
    fun meters(typed: String, current: Double?, unit: RideDistanceUnit): Double? {
        if (typed == field(current, unit)) return current
        return typed.toLongOrNull()?.let { it / RideUnits.distance(1.0, unit) }
    }

    fun digits(typed: String, max: Int): String = typed.filter { it in '0'..'9' }.take(max)

    fun date(epochDay: Long, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(LocalDate.ofEpochDay(epochDay))

    /** The date picker speaks UTC midnights. */
    fun pickerMillis(epochDay: Long): Long = LocalDate.ofEpochDay(epochDay).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun epochDay(pickerMillis: Long): Long = Math.floorDiv(pickerMillis, 86_400_000L)

    private fun whole(meters: Double, unit: RideDistanceUnit): Long = RideUnits.distance(meters, unit).roundToLong()
}
