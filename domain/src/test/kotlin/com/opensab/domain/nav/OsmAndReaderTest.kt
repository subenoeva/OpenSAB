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
        val read = read("200 m • Toma la 2ª salida y continúa", "Toma la 2ª salida y continúa Calle Mayor 80 m\n$SUMMARY", longWayRound(YELLOW))!!

        assertEquals(ManeuverType.ROUNDABOUT, read.maneuver)
        assertEquals("Toma la 2ª salida y continúa Calle Mayor", read.streetName)
        assertEquals("Take 12 exit and go", read("200 m • Take 12 exit and go", SUMMARY)!!.streetName)
    }

    /** Taiwanese and Cantonese write the slight and the sharp turn alike: neither is made up. */
    @Test
    fun aTextThatNamesTwoTurnsNamesNone() {
        val read = read("200 m • 向左急轉後直行", "向左急轉後直行 中山路 80 m\n$SUMMARY")!!

        assertEquals(ManeuverType.UNKNOWN, read.maneuver)
        assertEquals("向左急轉後直行 中山路", read.streetName)
    }

    @Test
    fun anUnknownTurnShowsDistanceAndItsWholeSentence() {
        val read = read("200 m • Fly over", "Fly over Main Street 80 m\n$SUMMARY")!!

        assertEquals(ManeuverType.UNKNOWN, read.maneuver)
        assertEquals("200 m", read.distanceFormatted)
        assertEquals("Fly over Main Street", read.streetName)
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

    /**
     * The last leg is the only one OsmAnd leaves without its sentence. What is left of the route does
     * not tell it: 5.5.4 wrote 150 m in the title and 100 m below.
     */
    @Test
    fun theLegWithoutASentenceIsTheOneToTheDestination() {
        assertEquals(ManeuverType.DESTINATION, read("150 m • Head", "100 m • <1 min • 12:23 • 0 km/h")!!.maneuver)
        assertEquals(ManeuverType.DESTINATION_RIGHT, read("150 m • Keep right and go", "150 m • <1 min • 12:23")!!.maneuver)
        assertEquals(ManeuverType.DESTINATION_LEFT, read("150 m • Keep left and go", "150 m • <1 min • 12:23")!!.maneuver)
        assertEquals(ManeuverType.STRAIGHT, read("150 m • Head", "Head 100 m\n250 m • <1 min • 12:23")!!.maneuver)
    }

    /** Without the line of what is left, a missing sentence may be a missing text: no arrival is made up. */
    @Test
    fun withoutTheSummaryNoArrivalIsTold() {
        for (text in listOf(null, "", "3 km • Home", "150 m • <1 min", "150 m • <1 min • ")) {
            for (turn in listOf("Head", "Keep left and go", "Keep right and go")) {
                val read = read("150 m • $turn", text)!!
                assertEquals("$turn, $text", ManeuverType.UNKNOWN, read.maneuver)
                assertEquals("150 m", read.distanceFormatted)
                assertEquals(turn, read.streetName)
            }
            assertEquals("no arrival to mistake it for", ManeuverType.TURN_RIGHT, read("150 m • Turn right and go", text)!!.maneuver)
        }
    }

    @Test
    fun aSentenceAloneIsATurnAndNotTheArrival() {
        val read = read("150 m • Keep right and go", "Keep right and go Main St 200 m")!!

        assertEquals(ManeuverType.FORK_RIGHT, read.maneuver)
        assertEquals("Main St", read.streetName)
        assertEquals(ManeuverType.FORK_LEFT, read("150 m • Keep left and go", "Keep left and go Main St 200 m")!!.maneuver)
        assertEquals(ManeuverType.STRAIGHT, read("150 m • Head", "Head Main St 200 m")!!.maneuver)
    }

    @Test
    fun theDistanceOfTheNextTurnIsDroppedInEveryUnit() {
        for (next in listOf("80 m", "1.2 km", "0.3 mi", "500 ft", "150 yd", "0,5 nmi")) {
            val read = read("$next • Turn left and go", "Turn left and go Main Street $next\n$SUMMARY")!!
            assertEquals(next, "Main Street", read.streetName)
            assertEquals(next, read.distanceFormatted)
        }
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

    /** Seen on OsmAnd 5.5.4 on leaving the route. */
    @Test
    fun offRouteWithTheDistanceStillAtZeroShowsOnlyTheWords() {
        val read = read("0 m • ", SUMMARY)!!

        assertEquals("Off route", read.title)
        assertEquals("", read.distanceFormatted)
        assertEquals("", read.streetName)
    }

    /** U+1D7CE and its like take two chars each. */
    @Test
    fun digitsOutsideTheBasicPlaneAreReadToo() {
        val zero = String(Character.toChars(0x1D7CE))
        val one = String(Character.toChars(0x1D7CF))

        assertEquals("", read("$zero m • ", SUMMARY)!!.distanceFormatted)
        assertEquals("", read("\u0660 م • ", SUMMARY)!!.distanceFormatted)
        assertEquals("$one$zero m", read("$one$zero m • ", SUMMARY)!!.distanceFormatted)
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

    /** OsmAnd posts everything twice, the second time for watches and under another key. */
    @Test
    fun theCopyForWatchesSaysNothingNew() {
        assertEquals(NavigationPresence.NOTHING_NEW, OsmAndReader.presence(notification("200 m • Head", SUMMARY, summary = false)))
    }

    @Test
    fun theDrawingTellsTheSideTheTextDoesNot() {
        for (road in listOf(YELLOW, GREEN, GREY)) {
            assertEquals(ManeuverType.ROUNDABOUT, drawn("Take 1 exit and go", shortWayRound(road)))
            assertEquals(ManeuverType.ROUNDABOUT_CW, drawn("Take 1 exit and go", shortWayRound(road).mirrored()))
            assertEquals(ManeuverType.ROUNDABOUT, drawn("Take 3 exit and go", longWayRound(road)))
            assertEquals(ManeuverType.ROUNDABOUT_CW, drawn("Take 3 exit and go", longWayRound(road).mirrored()))
            assertEquals(ManeuverType.UTURN, drawn("Make U-turn and go", backToTheLeft(road)))
            assertEquals(ManeuverType.UTURN_RIGHT, drawn("Make U-turn and go", backToTheLeft(road).mirrored()))
        }
    }

    /** A side made up would send the rider the wrong way round: the sentence is what is left. */
    @Test
    fun withNoSideInTheDrawingNoTurnIsNamedAndTheSentenceStays() {
        val unknownColor = 0xFF3366CC.toInt()
        for (icon in listOf(null, IconPixels(8, 8, IntArray(64)), longWayRound(unknownColor), backToTheLeft(unknownColor))) {
            val exit = read("200 m • Take 2 exit and go", "Take 2 exit and go Main Street 80 m\n$SUMMARY", icon)!!
            assertEquals(ManeuverType.UNKNOWN, exit.maneuver)
            assertEquals("Take 2 exit and go Main Street", exit.streetName)

            val back = read("200 m • Make U-turn and go", "Make U-turn and go Main Street 80 m\n$SUMMARY", icon)!!
            assertEquals(ManeuverType.UNKNOWN, back.maneuver)
            assertEquals("Make U-turn and go Main Street", back.streetName)
        }
    }

    @Test
    fun everyPublishedPackageHasTheReader() {
        for (pkg in listOf("net.osmand", "net.osmand.plus", "net.osmand.huawei", "net.osmand.dev")) {
            assertEquals(OsmAndReader, NavigationReaders.readerFor(pkg))
        }
    }

    private fun drawn(phrase: String, icon: IconPixels) = read("200 m • $phrase", SUMMARY, icon)!!.maneuver

    /** A square ring with the road in from below, out by the right without going round. */
    private fun shortWayRound(road: Int) = figure {
        ring()
        fill(18..21, 28..39, road)
        fill(18..29, 26..29, road)
        fill(26..37, 18..21, road)
        fill(26..29, 18..29, road)
    }

    /** The same ring, up the right side, over the top and out by the left. */
    private fun longWayRound(road: Int) = figure {
        ring()
        fill(18..21, 28..39, road)
        fill(18..29, 26..29, road)
        fill(26..29, 10..29, road)
        fill(10..29, 10..13, road)
        fill(2..13, 10..13, road)
    }

    /** Up the right, across, and down the left into a block wider than the road. */
    private fun backToTheLeft(road: Int) = figure {
        fill(28..31, 4..35, road)
        fill(8..31, 4..7, road)
        fill(8..11, 4..25, road)
        fill(3..16, 25..32, road)
    }

    private class Figure {
        val argb = IntArray(SIDE * SIDE)
        fun fill(xs: IntRange, ys: IntRange, color: Int) = ys.forEach { y -> xs.forEach { x -> argb[y * SIDE + x] = color } }
        fun ring() {
            fill(10..29, 10..29, RING)
            fill(14..25, 14..25, 0)
        }
    }

    private fun figure(draw: Figure.() -> Unit) = IconPixels(SIDE, SIDE, Figure().apply(draw).argb)

    private fun IconPixels.mirrored() =
        IconPixels(width, height, IntArray(argb.size) { argb[it / width * width + width - 1 - it % width] })

    private fun read(title: String, text: String?, icon: IconPixels? = null) =
        OsmAndReader.read(notification(title, text, icon = icon))

    private fun presence(title: String, text: String) = OsmAndReader.presence(notification(title, text))

    private fun notification(title: String, bigText: String?, summary: Boolean = true, icon: IconPixels? = null) =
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
                override val languages = listOf(english, spanish, arabic, taiwanese)
                override val offRoute = "Off route"
                override fun icon() = icon
            }
        )

    private fun language(vararg texts: Pair<String, String>) =
        mapOf("m" to "m", "km" to "km", "mile" to "mi", "foot" to "ft", "yard" to "yd", "nm" to "nmi") + texts

    private companion object {
        const val SIDE = 40
        const val RING = 0xFFD9D9D9.toInt()
        const val YELLOW = 0xFFFADE23.toInt()
        const val GREEN = 0xFF2EFF00.toInt()
        const val GREY = 0xFFC0C0C0.toInt()
        const val SUMMARY = "12 km • 15 min • 14:32 • 42 km/h"
    }
}
