package com.opensab.domain.ride.export

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.metrics.Stop
import com.opensab.domain.ride.metrics.StopKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Golden vector G8. */
class GpxWriterTest {

    private val g7 = Fix(
        timeMillis = 1_781_429_400_000L,
        latitude = 42.5,
        longitude = -8.8,
        altitudeMeters = 12.34,
        altitudeIsMsl = true,
        speedMps = 13.89,
        bearingDegrees = 90.5,
        horizontalAccuracyMeters = 4.2,
        satellites = 9,
        pressureHpa = 1013.2,
    )
    private val bare = Fix(timeMillis = g7.timeMillis + 60_000, latitude = 42.5, longitude = -8.79)

    private val expected = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="OpenSAB" xmlns="http://www.topografix.com/GPX/1/1" xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v2">
          <metadata>
            <name>A Illa &amp; Cambados</name>
            <time>2026-06-14T09:30:00.000Z</time>
          </metadata>
          <trk>
            <name>A Illa &amp; Cambados</name>
            <trkseg>
              <trkpt lat="42.5000000" lon="-8.8000000">
                <ele>12.34</ele>
                <time>2026-06-14T09:30:00.000Z</time>
                <extensions><gpxtpx:TrackPointExtension><gpxtpx:speed>13.89</gpxtpx:speed><gpxtpx:course>90.50</gpxtpx:course></gpxtpx:TrackPointExtension></extensions>
              </trkpt>
              <trkpt lat="42.5000000" lon="-8.7900000">
                <time>2026-06-14T09:31:00.000Z</time>
              </trkpt>
            </trkseg>
          </trk>
        </gpx>
    """.trimIndent() + "\n"

    private fun track(vararg segments: List<Fix>) = PrivacyTrimmer.trim(segments.map { RecordedTrack(it) }, 0, emptyList())

    @Test
    fun goldenVectorG8CharacterByCharacter() {
        assertEquals(expected, GpxWriter.write("A Illa & Cambados", g7.timeMillis, track(listOf(g7, bare))))
    }

    @Test
    fun aSpanishPhoneStillWritesADot() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            assertEquals(expected, GpxWriter.write("A Illa & Cambados", g7.timeMillis, track(listOf(g7, bare))))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun twoSegmentsAreTwoTrksegs() {
        val gpx = GpxWriter.write("x", g7.timeMillis, track(listOf(g7), listOf(bare)))

        assertEquals(2, Regex("<trkseg>").findAll(gpx).count())
    }

    @Test
    fun stopsAreWaypointsWhenAskedFor() {
        val stop = Stop(StopKind.STOPPED, 42.5, -8.8, g7.timeMillis, 150_000)

        val gpx = GpxWriter.write("x", g7.timeMillis, track(listOf(g7)), waypoints = listOf(stop))

        assertTrue(gpx.contains("  <wpt lat=\"42.5000000\" lon=\"-8.8000000\">\n    <time>2026-06-14T09:30:00.000Z</time>\n    <name>Stop</name>\n  </wpt>\n  <trk>"))
    }
}
