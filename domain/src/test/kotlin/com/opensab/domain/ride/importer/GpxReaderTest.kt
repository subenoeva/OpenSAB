package com.opensab.domain.ride.importer

import com.opensab.domain.ride.T0
import com.opensab.domain.ride.export.GpxWriter
import com.opensab.domain.ride.export.PrivacyTrimmer
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.referenceRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.Charset

class GpxReaderTest {

    private val now = T0 + 86_400_000L

    private fun read(text: String, charset: Charset = Charsets.UTF_8, limits: GpxLimits = GpxLimits()) =
        GpxReader.read(ByteArrayInputStream(text.toByteArray(charset)), now, limits)

    private fun problem(text: String, charset: Charset = Charsets.UTF_8, limits: GpxLimits = GpxLimits()): GpxProblem =
        assertThrows(GpxException::class.java) { read(text, charset, limits) }.problem

    private fun point(second: Int, lat: Any = 42.5, lon: Any = -8.8, extra: String = "") =
        "<trkpt lat=\"$lat\" lon=\"$lon\">$extra<time>2026-06-14T09:30:%02dZ</time></trkpt>".format(second)

    private fun gpx(body: String) = "<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">$body</gpx>"

    @Test
    fun whatTheAppExportsReadsBack() {
        val fixes = referenceRide.map { it.copy(altitudeMeters = 12.5, altitudeIsMsl = true, speedMps = 8.25, bearingDegrees = 90.0) }
        val text = GpxWriter.write("Costa & <mar> ñ", T0, PrivacyTrimmer.trim(listOf(RecordedTrack(fixes)), 0, emptyList()))

        val track = read(text).single()

        assertEquals("Costa & <mar> ñ", track.name)
        assertEquals(listOf(fixes.map { it.copy(horizontalAccuracyMeters = null) }), track.segments)
    }

    @Test
    fun eachTrackIsARideAndEachSegmentStaysApart() {
        val tracks = read(
            gpx(
                "<trk><name>a</name><trkseg>${point(0)}${point(1)}</trkseg><trkseg>${point(5)}${point(6)}</trkseg></trk>" +
                    "<trk><trkseg>${point(10)}${point(11)}</trkseg></trk>"
            )
        )
        assertEquals(listOf("a", null), tracks.map { it.name })
        assertEquals(listOf(2, 1), tracks.map { it.segments.size })
    }

    @Test
    fun aDoctypeIsRefusedBeforeAnyEntityIsRead() {
        val body = gpx("<trk><name>&x;</name><trkseg>${point(0)}${point(1)}</trkseg></trk>")
        val external = "<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>$body"
        val laughs = "<!DOCTYPE gpx [<!ENTITY a \"ha\"><!ENTITY x \"&a;&a;&a;\">]>$body"

        assertEquals(GpxProblem.NOT_GPX, problem(external))
        assertEquals(GpxProblem.NOT_GPX, problem(laughs))
        assertEquals("a wider encoding does not hide it", GpxProblem.NOT_GPX, problem("\uFEFF$external", Charsets.UTF_16LE))
        assertEquals(GpxProblem.NOT_GPX, problem("\uFEFF$external", Charsets.UTF_16BE))
        assertEquals(GpxProblem.NOT_GPX, problem(external, Charsets.UTF_16LE))
    }

    @Test
    fun aDoctypeSplitAcrossReadsIsStillSeen() {
        val bytes = "<!DOCTYPE gpx>${gpx("")}".toByteArray()
        val dripping = object : InputStream() {
            var at = 0
            override fun read() = if (at < bytes.size) bytes[at++].toInt() else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val next = read()
                if (next < 0) return -1
                b[off] = next.toByte()
                return 1
            }
        }
        assertEquals(GpxProblem.NOT_GPX, assertThrows(GpxException::class.java) { GpxReader.read(dripping, now) }.problem)
    }

    @Test
    fun sizesOutOfReasonStopTheRead() {
        val text = gpx("<trk><trkseg>${(0..9).joinToString("") { point(it) }}</trkseg></trk>")
        assertEquals(GpxProblem.TOO_LARGE, problem(text, limits = GpxLimits(bytes = 200)))
        assertEquals(GpxProblem.TOO_LARGE, problem(text, limits = GpxLimits(points = 9)))
        assertEquals(GpxProblem.TOO_LARGE, problem(gpx("<trk><trkseg/><trkseg/><trkseg/></trk>"), limits = GpxLimits(segments = 2)))
        assertEquals(GpxProblem.TOO_LARGE, problem(gpx("<trk/><trk/><trk/>"), limits = GpxLimits(tracks = 2)))
        assertEquals(GpxProblem.NOT_GPX, problem(gpx("<a>".repeat(500) + "</a>".repeat(500))))
    }

    @Test
    fun aNameWithoutEndIsCut() {
        val track = read(gpx("<trk><name>${"x".repeat(50_000)}</name><trkseg>${point(0)}${point(1)}</trkseg></trk>")).single()
        assertEquals(GpxReader.MAX_NAME, track.name!!.length)
    }

    @Test
    fun aPlannedRouteIsNotARide() {
        assertEquals(GpxProblem.NO_TIMES, problem(gpx("<trk><trkseg><trkpt lat=\"1\" lon=\"2\"/><trkpt lat=\"1\" lon=\"3\"/></trkseg></trk>")))
        assertEquals(GpxProblem.NO_TRACK, problem(gpx("<wpt lat=\"1\" lon=\"2\"/>")))
        assertEquals(GpxProblem.NOT_GPX, problem("<html/>"))
        assertEquals(GpxProblem.NOT_GPX, problem("not xml"))
        assertEquals(GpxProblem.NOT_GPX, problem(""))
    }

    @Test
    fun pointsThatCannotBeTrueAreLeftOut() {
        val track = read(
            gpx(
                "<trk><trkseg>${point(0)}${point(1, lat = 95)}${point(2, lon = "NaN")}${point(3, lat = "x")}" +
                    "${point(4)}${point(4)}${point(2)}" +
                    "<trkpt lat=\"1\" lon=\"1\"><time>2090-01-01T00:00:00Z</time></trkpt>" +
                    "${point(9, extra = "<ele>1e300</ele>")}</trkseg></trk>"
            )
        ).single()
        assertEquals(listOf(0L, 4_000L, 9_000L), track.segments.single().map { it.timeMillis - T0 })
        assertNull(track.segments.single().last().altitudeMeters)
    }

    @Test
    fun timesWithAnOffsetAndWithoutAZoneAreUnderstood() {
        val track = read(
            gpx(
                "<trk><trkseg><trkpt lat=\"1\" lon=\"1\"><time>2026-06-14T11:30:00+02:00</time></trkpt>" +
                    "<trkpt lat=\"1\" lon=\"1\"><time>2026-06-14T09:30:01</time></trkpt></trkseg></trk>"
            )
        ).single()
        assertEquals(listOf(T0, T0 + 1_000), track.segments.single().map { it.timeMillis })
    }

    @Test
    fun otherEncodingsRead() {
        val body = gpx("<trk><name>Peñíscola</name><trkseg>${point(0)}${point(1)}</trkseg></trk>")
        assertEquals("Peñíscola", read("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>$body", Charsets.ISO_8859_1).single().name)
        assertEquals("Peñíscola", read("\uFEFF$body", Charsets.UTF_16LE).single().name)
        assertEquals("Peñíscola", read("\uFEFF$body").single().name)
    }

    @Test
    fun theSameTrackAlwaysBecomesTheSameRide() {
        val text = gpx("<trk><name>a</name><trkseg>${point(0)}${point(1)}</trkseg></trk>")
        val first = read(text).single().toRide()
        assertEquals(first.document.id, read(text.replace(">a<", ">b<")).single().toRide().document.id)
        assertEquals("a", first.document.title)
        assertEquals(listOf(first.segments.single().document.id), first.document.segmentIds)
    }
}
