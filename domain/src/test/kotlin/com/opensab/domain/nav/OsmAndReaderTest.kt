package com.opensab.domain.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The texts are the ones OsmAnd's own code writes (`NavigationNotification.buildNotification` and
 * the `route_*` strings of its resources, commit b677504367025cbc0332a7c3c76e54ca5f9241b9).
 */
class OsmAndReaderTest {

    private val english = language(
        "route_roundabout_short" to "Take %1\$d exit and go",
        "route_head" to "Head",
        "route_tsll" to "Turn slightly left and go",
        "route_tl" to "Turn left and go",
        "route_tshl" to "Turn sharply left and go",
        "route_tslr" to "Turn slightly right and go",
        "route_tr" to "Turn right and go",
        "route_tshr" to "Turn sharply right and go",
        "route_tu" to "Make U-turn and go",
        "route_kl" to "Keep left and go",
        "route_kr" to "Keep right and go"
    )
    private val spanish = language(
        "route_roundabout_short" to "Toma la %1\$dª salida y continúa",
        "route_head" to "Inicia en",
        "route_tl" to "Gira a la izquierda en",
        "route_tr" to "Gira a la derecha en"
    )
    private val arabic = language("route_tr" to "انعطف يمينًا وواصل", "m" to "م", "km" to "كم")
    private val taiwanese = language("route_tsll" to "向左急轉後直行", "route_tshl" to "向左急轉後直行")

    @Test
    fun everyTurnIsNamedByOsmAndsOwnTexts() {
        mapOf(
            "Head" to ManeuverType.STRAIGHT,
            "Turn slightly left and go" to ManeuverType.TURN_SLIGHT_LEFT,
            "Turn left and go" to ManeuverType.TURN_LEFT,
            "Turn sharply left and go" to ManeuverType.TURN_SHARP_LEFT,
            "Turn slightly right and go" to ManeuverType.TURN_SLIGHT_RIGHT,
            "Turn right and go" to ManeuverType.TURN_RIGHT,
            "Turn sharply right and go" to ManeuverType.TURN_SHARP_RIGHT,
            "Make U-turn and go" to ManeuverType.UTURN,
            "Keep left and go" to ManeuverType.FORK_LEFT,
            "Keep right and go" to ManeuverType.FORK_RIGHT
        ).forEach { (phrase, maneuver) ->
            val read = read("350 m • $phrase", "$phrase Main Street 1.2 km\n$SUMMARY")!!
            assertEquals(phrase, maneuver, read.maneuver)
            assertEquals("350 m", read.distanceFormatted)
            assertEquals("Main Street", read.streetName)
            assertEquals(phrase, read.title)
        }
    }

    @Test
    fun aTurnInAnotherLanguageThanThePhonesIsFoundToo() {
        val read = read("1,2 km • Gira a la derecha en", "Gira a la derecha en A-6 hacia Madrid 300 m\n$SUMMARY")!!

        assertEquals(ManeuverType.TURN_RIGHT, read.maneuver)
        assertEquals("1,2 km", read.distanceFormatted)
        assertEquals("A-6 hacia Madrid", read.streetName)
    }

    @Test
    fun arabicWritesTheUnitFirstAndItsMarksAreDropped() {
        val read = read("\u200Fم 350 • انعطف يمينًا وواصل", "انعطف يمينًا وواصل شارع كم 1.2\n$SUMMARY")!!

        assertEquals(ManeuverType.TURN_RIGHT, read.maneuver)
        assertEquals("م 350", read.distanceFormatted)
        assertEquals("شارع", read.streetName)
    }

    /** The cluster has no figure for "the second exit": OsmAnd's sentence carries the number. */
    @Test
    fun aRoundaboutKeepsItsExitNumberInFrontOfTheStreet() {
        val read = read("200 m • Toma la 2ª salida y continúa", "Toma la 2ª salida y continúa Calle Mayor 80 m\n$SUMMARY")!!

        assertEquals(ManeuverType.ROUNDABOUT, read.maneuver)
        assertEquals("Toma la 2ª salida y continúa Calle Mayor", read.streetName)
        assertEquals("Take 12 exit and go", read("200 m • Take 12 exit and go", SUMMARY)!!.streetName)
    }

    /** Taiwanese and Cantonese write the slight and the sharp turn alike: neither is made up. */
    @Test
    fun aTextThatNamesTwoTurnsNamesNone() {
        val read = read("200 m • 向左急轉後直行", "向左急轉後直行 中山路 80 m\n$SUMMARY")!!

        assertEquals(ManeuverType.UNKNOWN, read.maneuver)
        assertEquals("中山路", read.streetName)
    }

    @Test
    fun anUnknownTurnStillShowsDistanceAndStreet() {
        val read = read("200 m • Fly over", "Fly over Main Street 80 m\n$SUMMARY")!!

        assertEquals(ManeuverType.UNKNOWN, read.maneuver)
        assertEquals("200 m", read.distanceFormatted)
        assertEquals("Main Street", read.streetName)
        assertEquals("Fly over", read.title)
    }

    @Test
    fun aStreetThatEndsInANumberKeepsIt() {
        assertEquals("Ruta 66", read("200 m • Head", "Head Ruta 66 80 m\n$SUMMARY")!!.streetName)
        assertEquals("Ruta 66", read("200 m • Turn left and go", "Turn left and go Ruta 66\n$SUMMARY")!!.streetName)
    }

    @Test
    fun withNoStreetTheOtherLinesAreNotTakenForOne() {
        assertEquals("", read("200 m • Turn left and go", SUMMARY)!!.streetName)
        assertEquals("", read("200 m • Turn left and go", "3 km • Home\n$SUMMARY")!!.streetName)
        assertEquals("", read("200 m • Turn left and go", "Turn left and go 80 m\n$SUMMARY")!!.streetName)
    }

    /** The last leg is a "Head" as long as what is left of the route. */
    @Test
    fun headingForTheEndOfTheRouteIsTheDestination() {
        assertEquals(ManeuverType.DESTINATION, read("850 m • Head", "850 m • 2 min • 14:32 • 42 km/h")!!.maneuver)
        assertEquals(ManeuverType.STRAIGHT, read("85 m • Head", "850 m • 2 min • 14:32")!!.maneuver)
    }

    @Test
    fun theArrivalTimeComesFromTheLastLine() {
        assertEquals("14:32", read("850 m • Head", "850 m • 2 min • 14:32 • 42 km/h")!!.etaFormatted)
        assertEquals("2:32 PM", read("850 m • Head", "850 m • 2 min • 2:32 PM")!!.etaFormatted)
    }

    /** Off route the title is the distance to it and an empty turn. */
    @Test
    fun offRouteIsSaidInWordsAndNamesNoTurn() {
        val read = read("120 m • ", SUMMARY)!!

        assertEquals(ManeuverType.UNKNOWN, read.maneuver)
        assertEquals("120 m", read.distanceFormatted)
        assertEquals("Off route", read.streetName)
        assertEquals("Off route", read.title)
    }

    @Test
    fun pausedOrStillCalculatingIsNotGuiding() {
        assertEquals(NavigationPresence.NOT_GUIDING, presence("Navigation", "Paused"))
        assertEquals(NavigationPresence.NOT_GUIDING, presence("Navegación", "Cálculo de la ruta..."))
        assertEquals(NavigationPresence.GUIDING, presence("200 m • Head", SUMMARY))
        assertEquals(NavigationPresence.GUIDING, presence("120 m • ", SUMMARY))
        assertNull(read("Navigation", "Paused"))
    }

    /** At the turn itself OsmAnd has no next one and writes a distance alone, always 0. */
    @Test
    fun aDistanceWithNoTurnSaysNothingNew() {
        assertEquals(NavigationPresence.NOTHING_NEW, presence("0 m", SUMMARY))
    }

    /** The copy for watches can outlive the guidance: OsmAnd does not cancel it when it stops. */
    @Test
    fun theCopyForWatchesSaysNothingNew() {
        assertEquals(NavigationPresence.NOTHING_NEW, OsmAndReader.presence(notification("200 m • Head", SUMMARY, summary = false)))
    }

    @Test
    fun theDrawingTellsTheSideTheTextDoesNot() {
        fun drawn(phrase: String, icon: IconPixels?) = read("200 m • $phrase", SUMMARY, icon = icon)!!.maneuver

        assertEquals(ManeuverType.ROUNDABOUT, drawn("Take 2 exit and go", arcTo(DrawnSide.RIGHT)))
        assertEquals(ManeuverType.ROUNDABOUT_CW, drawn("Take 2 exit and go", arcTo(DrawnSide.LEFT)))
        assertEquals(ManeuverType.ROUNDABOUT, drawn("Take 2 exit and go", null))
        assertEquals(ManeuverType.UTURN, drawn("Make U-turn and go", uTurnTo(DrawnSide.LEFT)))
        assertEquals(ManeuverType.UTURN_RIGHT, drawn("Make U-turn and go", uTurnTo(DrawnSide.RIGHT)))
        assertEquals(ManeuverType.UTURN, drawn("Make U-turn and go", null))
        assertEquals(ManeuverType.TURN_RIGHT, drawn("Turn right and go", arcTo(DrawnSide.LEFT)))
    }

    @Test
    fun everyPublishedPackageHasTheReader() {
        for (pkg in listOf("net.osmand", "net.osmand.plus", "net.osmand.huawei", "net.osmand.dev")) {
            assertEquals(OsmAndReader, NavigationReaders.readerFor(pkg))
        }
    }

    private enum class DrawnSide { LEFT, RIGHT }

    /** The part of the ring to follow leaves the stem to one side; the rest of the ring is grey. */
    private fun arcTo(side: DrawnSide): IconPixels = drawing { fill ->
        fill(16..55, 25..55, RING)
        fill(32..39, 20..65, ARROW)
        if (side == DrawnSide.RIGHT) fill(40..55, 40..55, ARROW) else fill(16..31, 40..55, ARROW)
    }

    /** Up one side, over, and an arrowhead wider than the stem coming down the other. */
    private fun uTurnTo(side: DrawnSide): IconPixels = drawing { fill ->
        val (stem, down, head) = if (side == DrawnSide.RIGHT) {
            Triple(16..23, 48..55, 36..67)
        } else {
            Triple(48..55, 16..23, 4..35)
        }
        fill(16..55, 8..15, ARROW)
        fill(stem, 8..61, ARROW)
        fill(down, 8..45, ARROW)
        fill(head, 45..60, ARROW)
    }

    private fun drawing(draw: ((IntRange, IntRange, Int) -> Unit) -> Unit): IconPixels {
        val size = 72
        val argb = IntArray(size * size)
        draw { xs, ys, color -> ys.forEach { y -> xs.forEach { x -> argb[y * size + x] = color } } }
        return IconPixels(size, size, argb)
    }

    private fun read(title: String, text: String, icon: IconPixels? = null) =
        OsmAndReader.read(notification(title, text, icon = icon))

    private fun presence(title: String, text: String) = OsmAndReader.presence(notification(title, text))

    private fun notification(title: String, bigText: String, summary: Boolean = true, icon: IconPixels? = null) =
        NavigationNotification(
            packageName = "net.osmand.plus",
            arrow = null,
            title = title,
            text = null,
            subText = null,
            progress = null,
            progressMax = null,
            shortCriticalText = null,
            bigText = bigText,
            isGroupSummary = summary,
            app = object : NavigationAppView {
                override val languages = sequenceOf(english, spanish, arabic, taiwanese)
                override val offRoute = "Off route"
                override fun icon() = icon
            }
        )

    private fun language(vararg texts: Pair<String, String>) =
        mapOf("m" to "m", "km" to "km", "mile" to "mi", "foot" to "ft", "yard" to "yd", "nm" to "nmi") + texts

    private companion object {
        const val SUMMARY = "12 km • 15 min • 14:32 • 42 km/h"
        const val ARROW = 0xFFFADE23.toInt()
        const val RING = 0xFFD9D9D9.toInt()
    }
}
