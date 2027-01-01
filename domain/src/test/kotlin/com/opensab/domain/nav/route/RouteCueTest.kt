package com.opensab.domain.nav.route

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The own route without words, and the words it gets, which are those of 1.4.0. */
class RouteCueTest {

    private class Words(tag: String) : RouteTextResolver {
        override val locale: Locale = Locale.forLanguageTag(tag)
        override fun resolve(word: RouteWord) = word.name
    }

    private val writer = RouteInstructionWriter(Words("es"))

    private fun guiding(
        meters: Double,
        status: RouteStatus = RouteStatus.ON_ROUTE,
        bearing: Double = 0.0,
        name: String? = null,
        toEnd: Boolean = false,
    ) = OwnRoute.guiding(RouteGuidance(status, meters, bearing, name, toEnd))

    private fun distance(meters: Double) = RouteHeadline.Distance(RouteDistance.of(meters))

    @Test
    fun everyStateHasItsHeadline() {
        val searching = OwnRoute.searching()
        assertEquals(RouteCue(RouteHeadline.Word(RouteWord.SEARCHING_GPS)), searching.route)
        assertEquals(ManeuverType.UNKNOWN, searching.maneuver)

        val arrived = guiding(3.0, RouteStatus.ARRIVED)
        assertEquals(RouteCue(RouteHeadline.Word(RouteWord.ARRIVED)), arrived.route)
        assertEquals(ManeuverType.DESTINATION, arrived.maneuver)

        val onRoute = guiding(123.0, bearing = 359.0)
        assertEquals(RouteCue(distance(120.0), listOf(RoutePart.Word(RouteWord.NORTH))), onRoute.route)
        assertEquals(ManeuverType.UNKNOWN, onRoute.maneuver)

        for (instruction in listOf(searching, arrived, onRoute)) {
            assertEquals("", instruction.title + instruction.streetName + instruction.distanceFormatted)
            assertTrue(instruction.fromOwnRoute)
            assertEquals(0L, instruction.timestamp)
        }
    }

    @Test
    fun itIsWrittenLikeInOnePointFour() {
        fun assertWritten(distance: String, detail: String, instruction: NavInstruction) {
            val written = writer.write(instruction)
            assertEquals(distance to detail, written.distanceFormatted to written.streetName)
            assertEquals(distance, written.title)
        }
        assertWritten("120 m", "NORTH", guiding(123.0, bearing = 359.0))
        assertWritten("450 m", "SOUTHWEST - Fuel", guiding(440.0, bearing = 225.0, name = "Fuel"))
        assertWritten("1,0 km", "OFF_ROUTE - EAST", guiding(990.0, RouteStatus.OFF_ROUTE, 90.0))
        assertWritten("12 km", "WRONG_WAY - WEST", guiding(12_300.0, RouteStatus.WRONG_WAY, 270.0))
        assertWritten("10 km", "NORTH - ROUTE_START", guiding(9_960.0, RouteStatus.APPROACHING))
        assertWritten("120 m", "NORTH - ROUTE_END", guiding(123.0, toEnd = true))
    }

    @Test
    fun aStateWithoutDistanceHasOnlyATitle() {
        for ((word, instruction) in listOf("SEARCHING_GPS" to OwnRoute.searching(), "ARRIVED" to guiding(3.0, RouteStatus.ARRIVED))) {
            val written = writer.write(instruction)
            assertEquals(word, written.title)
            assertEquals("", written.distanceFormatted + written.streetName)
        }
    }

    @Test
    fun theFiguresTurnWhereTheyDid() {
        val figures = listOf(299, 300, 974, 975, 999, 1_000, 9_949, 9_950).map { writer.write(guiding(it.toDouble())).title }
        assertEquals(listOf("300 m", "300 m", "950 m", "1,0 km", "1,0 km", "1,0 km", "9,9 km", "10 km"), figures)
    }

    @Test
    fun eachLanguageHasItsDecimalSeparator() {
        val headline = guiding(1_300.0).route!!.headline
        assertEquals("1,3 km", RouteInstructionWriter(Words("de")).headline(headline))
        assertEquals("1.3 km", RouteInstructionWriter(Words("en")).headline(headline))
    }

    /** Or every position would draw the cluster again to write the same. */
    @Test
    fun whatReadsTheSameIsTheSame() {
        assertEquals(guiding(119.0), guiding(121.0))
        assertEquals(guiding(1_310.0), guiding(1_340.0))
        assertNotEquals(guiding(1_310.0), guiding(1_390.0))
    }

    @Test
    fun aNameIsNeverReadAsAFormat() {
        val instruction = guiding(120.0, name = "Café 100% %s")
        assertEquals("NORTH - Café 100% %s", writer.write(instruction).streetName)
        assertFalse("Café" in instruction.toString())
        assertFalse("Café" in instruction.route.toString())
    }

    @Test
    fun anInstructionOfAnotherAppComesBackUntouched() {
        val instruction = NavInstruction("Turn", "Street", "90 m", ManeuverType.TURN_LEFT)
        assertSame(instruction, writer.write(instruction))
    }
}
