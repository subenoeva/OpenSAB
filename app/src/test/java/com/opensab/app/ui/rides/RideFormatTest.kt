package com.opensab.app.ui.rides

import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideMinimumDistance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RideFormatTest {

    private val spanish = Locale.forLanguageTag("es-ES")

    @Test
    fun distancesUseTheRidersDecimalSeparatorAndUnit() {
        assertEquals("42,3 km", RideFormat.distance(42_300.0, RideDistanceUnit.KILOMETERS, spanish))
        assertEquals("26.3 mi", RideFormat.distance(42_300.0, RideDistanceUnit.MILES, Locale.US))
        assertEquals("184 km", RideFormat.distance(184_400.0, RideDistanceUnit.KILOMETERS, spanish))
    }

    @Test
    fun aMinimumIsAWholeFigureWithItsUnit() {
        fun both(minimum: RideMinimumDistance) =
            listOf(RideDistanceUnit.KILOMETERS, RideDistanceUnit.MILES).map { RideFormat.minimum(minimum, it) }
        assertEquals(listOf("5 km", "3 mi"), both(RideMinimumDistance.SHORT))
        assertEquals(listOf("20 km", "12 mi"), both(RideMinimumDistance.LONG))
    }

    @Test
    fun durationsReadAsHoursAndMinutes() {
        assertEquals("1 h 32 min", RideFormat.duration(5_520_000))
        assertEquals("12 min", RideFormat.duration(720_000))
        assertEquals("0 min", RideFormat.duration(20_000))
    }

    @Test
    fun theLiveClockIsHoursColonMinutes() {
        assertEquals("1:12", RideFormat.clock(4_320_000))
        assertEquals("0:05", RideFormat.clock(300_000))
    }

    @Test
    fun aSplitReadsAsMinutesAndSeconds() {
        assertEquals("2:47", RideFormat.pace(167_400))
    }

    @Test
    fun speedsAreWholeNumbers() {
        assertEquals("100 km/h", RideFormat.speed(27.7778, RideDistanceUnit.KILOMETERS, spanish))
        assertEquals("62 mph", RideFormat.speed(27.7778, RideDistanceUnit.MILES, Locale.US))
    }

    @Test
    fun metresAreWholeNumbers() {
        assertEquals("1.234 m", RideFormat.meters(1_234.4, spanish))
    }

    @Test
    fun aRideWithoutTitleIsNamedByItsLocalStartLikeInTheList() {
        val ride = com.opensab.domain.ride.store.RideDocument(
            id = "a",
            summary = com.opensab.domain.ride.RideSummary(1, 1_796_931_780_000L, 1_796_932_440_000L, 5_000.0, 660_000, 480_000),
        )

        val madrid = java.time.ZoneId.of("Europe/Madrid")
        val name = RideFormat.rideName(ride, madrid, spanish)

        assertEquals(RideFormat.dateTime(1_796_931_780_000L, madrid, spanish), name)
        assertTrue(name, name.startsWith("10 dic 2026") && "2026-12-10" !in name)
        assertEquals("Costa", RideFormat.rideName(ride.copy(title = "Costa"), java.time.ZoneId.of("Europe/Madrid"), spanish))
    }

    @Test
    fun aClimbTakesItsSignFromTheRoundedMetres() {
        assertEquals("+20 m", RideFormat.signedMeters(19.6, spanish))
        assertEquals("-4 m", RideFormat.signedMeters(-4.2, spanish))
        assertEquals("0 m", RideFormat.signedMeters(0.3, spanish))
        assertEquals("0 m", RideFormat.signedMeters(-0.4, spanish))
    }
}
