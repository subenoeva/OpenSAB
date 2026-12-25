package com.opensab.domain.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The first two notifications are real, in English, with other street names; the rest only check what is not known. */
class CalimotoReaderTest {

    @Test
    fun aRoundaboutKeepsItsExitNumberInFrontOfTheStreet() {
        val read = read("in 700 meters At the roundabout, take exit 2", "At the roundabout, take exit 2 onto Stationslaan")!!

        assertEquals("700 meters", read.distanceFormatted)
        assertEquals(ManeuverType.ROUNDABOUT, read.maneuver)
        assertEquals("take exit 2 onto Stationslaan", read.streetName)
        assertEquals("At the roundabout, take exit 2", read.title)
        assertNull(read.etaFormatted)
    }

    @Test
    fun aRightTurnIsReadWithItsStreet() {
        val read = read("in 2 kilometers Turn right", "Turn right onto Kerkstraat")!!

        assertEquals("2 kilometers", read.distanceFormatted)
        assertEquals(ManeuverType.TURN_RIGHT, read.maneuver)
        assertEquals("Kerkstraat", read.streetName)
    }

    /** What is left to the destination is posted apart and is not the distance to the turn. */
    @Test
    fun theDistanceToTheDestinationIsNotShownAsTheTurns() {
        val notification = notification("in 2 kilometers Turn right", "Turn right onto Kerkstraat").copy(shortCriticalText = "4 km")

        assertEquals("2 kilometers", CalimotoReader.read(notification)!!.distanceFormatted)
    }

    @Test
    fun aTurnNobodyHasSeenYetKeepsItsWholeSentenceAndNamesNone() {
        val other = read("in 300 meters Fly over", "Fly over onto Kerkstraat")!!
        assertEquals("300 meters", other.distanceFormatted)
        assertEquals(ManeuverType.UNKNOWN, other.maneuver)
        assertEquals("Fly over onto Kerkstraat", other.streetName)

        val noStreet = read("in 300 meters Turn right", "Turn right")!!
        assertEquals(ManeuverType.TURN_RIGHT, noStreet.maneuver)
        assertEquals("", noStreet.streetName)
    }

    @Test
    fun whatIsNotGuidanceIsNotRead() {
        for ((title, text) in listOf(
            "Recording" to "12 km",
            "Recording 12 km" to "Tap to open",
            "in 2 kilometers Turn right" to null,
            "in 2 kilometers" to "Turn right onto Kerkstraat",
            "in 2 kilometers Turn" to "Turning point",
            "2 min Turn right" to "Turn right onto Kerkstraat",
            "in 2 min Turn right" to "Turn right onto Kerkstraat",
            "2 kilometers Turn right" to "Turn right onto Kerkstraat",
            "Navigation paused in 2 kilometers Turn right" to "Turn right onto Kerkstraat",
            "12 km Recording ride" to "Recording ride",
            "15 minutes Paused" to "Paused",
            "in 2 kilometers Turn right" to "Turn right — Navigation paused",
            "in 700 meters At the roundabout, take exit 2" to "At the roundabout, take exit 2. Navigation paused",
            null to null
        )) {
            assertEquals("$title", NavigationPresence.NOT_GUIDING, CalimotoReader.presence(notification(title, text)))
            assertNull("$title", read(title, text))
        }
        val passing = notification("in 2 kilometers Turn right", "Turn right onto Kerkstraat").copy(isForegroundService = false)
        assertNull(CalimotoReader.read(passing))
    }

    @Test
    fun calimotoHasTheReader() {
        assertSame(CalimotoReader, NavigationReaders.readerFor("com.calimoto.calimoto"))
    }

    private fun read(title: String?, text: String?) = CalimotoReader.read(notification(title, text))

    private fun notification(title: String?, text: String?) = NavigationNotification(
        packageName = "com.calimoto.calimoto",
        arrow = null,
        title = title,
        text = text,
        subText = null,
        progress = 0,
        progressMax = 1000,
        shortCriticalText = null,
        isForegroundService = true
    )
}
