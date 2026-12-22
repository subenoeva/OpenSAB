package com.opensab.domain.nav.route

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.export.ExportableTrack
import com.opensab.domain.ride.export.GpxWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class GpxRouteReaderTest {

    private fun read(body: String, prolog: String = "<?xml version=\"1.0\"?>", maxBytes: Long = 1_000_000, maxPoints: Int = 1_000) =
        GpxRouteReader.read(ByteArrayInputStream((prolog + body).toByteArray()), maxBytes, maxPoints)

    private fun route(body: String): GpxRoute = (read("<gpx>$body</gpx>") as GpxReadResult.Success).route

    private fun assertFails(problem: GpxProblem, result: GpxReadResult) = assertEquals(GpxReadResult.Failure(problem), result)

    private fun points(tag: String, vararg at: Pair<Int, Int>) =
        at.joinToString("") { (lat, lon) -> "<$tag lat=\"$lat\" lon=\"$lon\"/>" }

    @Test
    fun `a track joins its segments and takes the named waypoints`() {
        val route = route(
            "<metadata><name>File</name></metadata><wpt lat=\"1\" lon=\"1\"><name> Fuel </name></wpt><wpt lat=\"2\" lon=\"2\"/>" +
                "<trk><name>Pass &amp; back</name><trkseg>${points("trkpt", 1 to 1, 1 to 1, 1 to 2)}</trkseg>" +
                "<trkseg>${points("trkpt", 1 to 3)}</trkseg></trk>"
        )
        assertEquals("Pass & back", route.name)
        assertEquals(RouteKind.TRACK, route.kind)
        assertEquals(listOf(LatLon(1.0, 1.0), LatLon(1.0, 2.0), LatLon(1.0, 3.0)), route.points.map { it.position })
        assertEquals(listOf(RoutePoint(LatLon(1.0, 1.0), "Fuel")), route.waypoints)
    }

    @Test
    fun `it follows the first track with a line, then the route, then the waypoints`() {
        val empty = "<trk><name>Empty</name><trkseg>${points("trkpt", 9 to 9)}</trkseg></trk>"
        val rte = "<rte><name>R</name><rtept lat=\"5\" lon=\"5\"><name>P</name></rtept></rte>"
        val trk = "<trk><name>T</name><trkseg>${points("trkpt", 1 to 1, 2 to 2)}</trkseg></trk>"
        assertEquals("T", route(empty + rte + trk + trk.replace("T<", "U<")).name)
        assertEquals(2, route(trk + trk).points.size)
        assertEquals(listOf(RoutePoint(LatLon(5.0, 5.0), "P")), route(empty + rte).points)
        assertEquals(RouteKind.POINTS, route(points("wpt", 1 to 1, 2 to 2)).kind)
    }

    @Test
    fun `a route extension or a prefix does not confuse it`() {
        val body = "<g:rte><g:rtept lat=\"1\" lon=\"1\"><g:extensions><x:RoutePointExtension><x:name>No</x:name>" +
            "<x:rpt lat=\"3\" lon=\"3\"/></x:RoutePointExtension></g:extensions></g:rtept></g:rte>"
        val result = read("<g:gpx xmlns:g=\"http://www.topografix.com/GPX/1/1\">$body</g:gpx>") as GpxReadResult.Success
        assertEquals(listOf(RoutePoint(LatLon(1.0, 1.0))), result.route.points)
    }

    @Test
    fun `it reads what the ride log exports`() {
        val fixes = listOf(Fix(0, 40.0, -3.0), Fix(1_000, 40.001, -3.0))
        val gpx = GpxWriter.write("Mine", 0, ExportableTrack(listOf(fixes)))
        val result = GpxRouteReader.read(gpx.byteInputStream()) as GpxReadResult.Success
        assertEquals("Mine", result.route.name)
        assertEquals(fixes.map { it.position }, result.route.points.map { it.position })
    }

    @Test
    fun `points nobody can be at are left out`() {
        val bad = "<trkpt lat=\"91\" lon=\"0\"/><trkpt lat=\"NaN\" lon=\"0\"/><trkpt lat=\"1\"/><trkpt lat=\"1\" lon=\"Infinity\"/>"
        assertEquals(2, route("<trk><trkseg>${points("trkpt", 1 to 1)}$bad${points("trkpt", 2 to 2)}</trkseg></trk>").points.size)
    }

    @Test
    fun `an external entity is never opened`() {
        val secret = kotlin.io.path.createTempFile("secret", ".txt").toFile().apply { writeText("SECRET") }
        try {
            val doctype = "<!DOCTYPE gpx [<!ENTITY x SYSTEM \"${secret.toURI()}\">]>"
            assertFails(GpxProblem.NOT_GPX, read("$doctype<gpx><wpt lat=\"1\" lon=\"1\"><name>&x;</name></wpt></gpx>"))
        } finally {
            secret.delete()
        }
    }

    @Test
    fun `any document type is refused, expansion bombs included`() {
        val bomb = "<!DOCTYPE gpx [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;\">]>"
        val good = "<gpx><wpt lat=\"1\" lon=\"1\"><name>x</name></wpt></gpx>"
        assertTrue(read(good) is GpxReadResult.Success)
        assertFails(GpxProblem.NOT_GPX, read(bomb + good.replace("x<", "&b;<")))
        assertFails(GpxProblem.NOT_GPX, read("<!DOCTYPE gpx SYSTEM \"http://127.0.0.1:1/x.dtd\">$good"))
        val utf16 = "<?xml version=\"1.0\" encoding=\"UTF-16\"?>$bomb$good".toByteArray(Charsets.UTF_16)
        assertFails(GpxProblem.NOT_GPX, GpxRouteReader.read(ByteArrayInputStream(utf16)))
    }

    @Test
    fun `size, points and depth are bounded`() {
        val track = "<trk><trkseg>${points("trkpt", 1 to 1, 2 to 2, 3 to 3)}</trkseg></trk>"
        assertFails(GpxProblem.TOO_LARGE, read("<gpx>$track</gpx>", maxPoints = 2))
        assertFails(GpxProblem.TOO_LARGE, read("<gpx>$track${" ".repeat(20_000)}</gpx>", maxBytes = 10_000))
        assertFails(GpxProblem.NOT_GPX, read("<gpx>${"<a>".repeat(200)}${"</a>".repeat(200)}</gpx>"))
        assertEquals(80, route("<wpt lat=\"1\" lon=\"1\"><name>${"n".repeat(5_000)}</name></wpt>").points[0].name!!.length)
    }

    @Test
    fun `what is not a route says why`() {
        assertFails(GpxProblem.NOT_GPX, read("", prolog = ""))
        assertFails(GpxProblem.NOT_GPX, read("not xml", prolog = ""))
        assertFails(GpxProblem.NOT_GPX, read("<kml/>"))
        assertFails(GpxProblem.NOT_GPX, read("<gpx><trk>"))
        assertFails(GpxProblem.NO_ROUTE, read("<gpx/>"))
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        }
        assertFails(GpxProblem.UNREADABLE, GpxRouteReader.read(broken))
    }

    @Test
    fun `the store keeps the last good route`() {
        val dir = kotlin.io.path.createTempDirectory("route").toFile()
        try {
            val store = FileRouteStore(java.io.File(dir, "nested/route.gpx"))
            assertEquals(null, store.load())
            store.save("<gpx><metadata><name>One</name></metadata><wpt lat=\"1\" lon=\"1\"/></gpx>".byteInputStream())
            assertFails(GpxProblem.NOT_GPX, store.save("junk".byteInputStream()))
            assertEquals("One", store.load()?.name)
            store.save("<gpx><metadata><name>Two</name></metadata><wpt lat=\"1\" lon=\"1\"/></gpx>".byteInputStream())
            assertEquals("Two", store.load()?.name)
            store.finished = true
            assertTrue(FileRouteStore(java.io.File(dir, "nested/route.gpx")).finished)
            store.save("<gpx><wpt lat=\"1\" lon=\"1\"/></gpx>".byteInputStream())
            assertFalse("a new route is not finished", store.finished)
            store.finished = true
            store.clear()
            assertEquals(null, store.load())
            assertFalse(java.io.File(dir, "nested").list().orEmpty().any())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a route the GPS cannot tell apart is refused, and a single place is not`() {
        fun square(tag: String, side: Int) = listOf(M(0, 0), M(side, 0), M(side, side), M(0, side), M(0, 0))
            .joinToString("") { with(it.position) { "<$tag lat=\"$latitude\" lon=\"$longitude\"/>" } }
        val kinds = listOf<(Int) -> String>(
            { "<gpx><trk><trkseg>${square("trkpt", it)}</trkseg></trk></gpx>" },
            { "<gpx><rte>${square("rtept", it)}</rte></gpx>" },
            { "<gpx>${square("wpt", it)}</gpx>" },
        )
        for (gpx in kinds) {
            for (side in listOf(10, 25)) assertFails(GpxProblem.TOO_SMALL, read(gpx(side)))
            for (side in listOf(50, 100, 200)) assertTrue("side $side", read(gpx(side)) is GpxReadResult.Success)
        }
        assertEquals(2, route(points("wpt", 1 to 1, 1 to 1)).points.size)
    }
}
