package com.opensab.app.source.text

import com.opensab.cluster.text.TextBudget
import com.opensab.domain.settings.ClusterLanguage
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ResourceRideFiguresTest {

    private val spanish = Locale.forLanguageTag("es")

    @Test
    fun aDecimalUpToAHundredAndNoneFromThere() {
        val english = ResourceRideFigures { Locale.ENGLISH }
        assertEquals("12.3 km", english.distance(12_300.0, RideDistanceUnit.KILOMETERS))
        assertEquals("12,3 km", ResourceRideFigures { spanish }.distance(12_300.0, RideDistanceUnit.KILOMETERS))
        assertEquals("99.9 km", english.distance(99_940.0, RideDistanceUnit.KILOMETERS))
        assertEquals("124 km", english.distance(124_400.0, RideDistanceUnit.KILOMETERS))
        assertEquals("0:42", english.clock(42 * 60_000L))
    }

    @Test
    fun everyFigureFitsTheLine() {
        val sanitizer = AsciiFoldingTextSanitizer()
        for (tag in ClusterLanguage.TAGS) for (unit in RideDistanceUnit.entries) {
            val figures = ResourceRideFigures { Locale.forLanguageTag(tag) }
            val metersPerUnit = if (unit == RideDistanceUnit.MILES) 1_609.344 else 1_000.0
            for (distance in listOf(0.0, 99.9, 1_234.0, 9_999.0)) {
                val line = "${figures.distance(distance * metersPerUnit, unit)} · ${figures.clock((99 * 60 + 59) * 60_000L)}"
                assertTrue("$tag: $line", line.toByteArray().size <= TextBudget.LINE.maxBytes)
                assertFalse("$tag: $line", '?' in sanitizer.toAscii(line))
            }
        }
    }

    /** 42.3 km in 38 minutes. */
    @Test
    fun theAverageOfTheApprovedExample() {
        val average = 42_300.0 * 1_000.0 / 2_280_000
        val english = ResourceRideFigures { Locale.ENGLISH }
        assertEquals("67 km/h", english.speed(average, RideDistanceUnit.KILOMETERS))
        assertEquals("42 mph", english.speed(average, RideDistanceUnit.MILES))

        val sanitizer = AsciiFoldingTextSanitizer()
        for (tag in ClusterLanguage.TAGS) for (unit in RideDistanceUnit.entries) for (speed in listOf(average, 400.0)) {
            val line = ResourceRideFigures { Locale.forLanguageTag(tag) }.speed(speed, unit)
            assertTrue("$tag: $line", line.none { it == '\u202F' || it == '\u00A0' })
            assertFalse("$tag: $line", '?' in sanitizer.toAscii(line))
        }
    }

    @Test
    fun theLanguageIsReadOnEveryCall() {
        var locale = Locale.ENGLISH
        val figures = ResourceRideFigures { locale }
        assertEquals("12.3 km", figures.distance(12_300.0, RideDistanceUnit.KILOMETERS))
        locale = spanish
        assertEquals("12,3 km", figures.distance(12_300.0, RideDistanceUnit.KILOMETERS))
    }
}
