package com.opensab.domain.ride

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePreviewTest {

    private val unevenBend = listOf(
        LatLon(0.0, 0.0), LatLon(0.00005, 0.0009), LatLon(-0.00004, 0.001), LatLon(0.0, 0.0019),
    )

    @Test
    fun encodesThePublishedPolylineExample() {
        val points = listOf(LatLon(38.5, -120.2), LatLon(40.7, -120.95), LatLon(43.252, -126.453))

        assertEquals("_p~iF~ps|U_ulLnnqC_mqNvxq`@", RoutePreview.encode(points))
    }

    @Test
    fun decodesWhatItEncodes() {
        val points = listOf(LatLon(42.5, -8.8), LatLon(42.50001, -8.79), LatLon(42.509, -8.79))

        assertEquals(points, RoutePreview.decode(RoutePreview.encode(points)))
    }

    @Test
    fun aStraightLineSimplifiesToItsEnds() {
        val origin = LatLon(42.5, -8.8)
        val line = (0..99).map { east(origin, it * 10.0) }

        assertEquals(listOf(line.first(), line.last()), RoutePreview.simplify(line))
    }

    @Test
    fun equalDeviationsKeepTheFirstPointInTrackOrder() {
        val start = LatLon(0.0, 0.0)
        val first = LatLon(0.00005, 0.0009)
        val second = LatLon(0.00005, 0.001)
        val end = LatLon(0.0, 0.0019)

        assertEquals(listOf(start, first, end), RoutePreview.simplify(listOf(start, first, second, end)))
    }

    @Test
    fun aTighterBudgetDropsTheWholeBendWithoutRescanningTheTrack() {
        // Both deviations from the baseline are below 8 m, but the second point
        // lies over 8 m from the segment between the first bend and the end.
        val track = unevenBend
        var reads = 0
        val points = object : AbstractList<LatLon>() {
            override val size = track.size
            override fun get(index: Int): LatLon = track[index].also { reads++ }
        }

        assertEquals(track, RoutePreview.simplify(points))
        val onePass = reads
        reads = 0
        assertEquals(listOf(track.first(), track.last()), RoutePreview.simplify(points, maxPoints = 3))
        assertTrue(reads <= onePass)
    }

    @Test
    fun aTighterBudgetDropsTheWholeBendInReverse() {
        // In reverse, the parent split is the last endpoint of the child segment.
        val track = unevenBend.reversed()

        assertEquals(track, RoutePreview.simplify(track))
        assertEquals(listOf(track.first(), track.last()), RoutePreview.simplify(track, maxPoints = 3))
    }

    @Test
    fun increasingTheToleranceKeepsTheTwoLargerBendsAndBothEnds() {
        val start = LatLon(0.0, 0.0)
        val first = LatLon(0.0002, 0.001)
        val small = LatLon(0.00003, 0.002)
        val second = LatLon(-0.0002, 0.003)
        val end = LatLon(0.0, 0.004)
        val line = listOf(start, first, small, second, end)

        assertEquals(line, RoutePreview.simplify(line))
        assertEquals(listOf(start, first, second, end), RoutePreview.simplify(line, maxPoints = 4))
        assertEquals(listOf(start, end), RoutePreview.simplify(line, maxPoints = 1))
    }

    @Test
    fun runsAreKeptApart() {
        val origin = LatLon(42.5, -8.8)
        val first = (0..9).map { east(origin, it * 10.0) }
        val second = (0..9).map { east(origin, 5_000 + it * 10.0) }

        val runs = RoutePreview.simplifyRuns(listOf(first, second))

        assertEquals(listOf(first.first(), first.last(), second.first(), second.last()), runs.points)
        assertEquals(listOf(2), runs.breaks)
    }

    @Test
    fun oneRunIsSimplifiedAsAlways() {
        assertEquals(PreviewRuns(RoutePreview.simplify(unevenBend), emptyList()), RoutePreview.simplifyRuns(listOf(unevenBend)))
        assertEquals(PreviewRuns(emptyList(), emptyList()), RoutePreview.simplifyRuns(emptyList()))
    }

    @Test
    fun aRunOfOnePointHasNoLine() {
        val origin = LatLon(42.5, -8.8)
        val line = listOf(origin, east(origin, 100.0))

        assertEquals(PreviewRuns(line, emptyList()), RoutePreview.simplifyRuns(listOf(listOf(east(origin, -50.0)), line, listOf(east(origin, 900.0)))))
    }

    @Test
    fun aHundredPausesKeepThePreviewWithinItsBudget() {
        val origin = LatLon(42.5, -8.8)
        // The even runs are the long ones, and every run bends.
        val runs = (0..100).map { run ->
            (0..40).map { GeoMath.offsetMeters(origin, northMeters = if (it % 2 == 0) 0.0 else 30.0, eastMeters = run * 1_000 + it * (if (run % 2 == 0) 20.0 else 5.0)) }
        }

        val preview = RoutePreview.simplifyRuns(runs)

        assertTrue(preview.points.size <= 64)
        assertEquals(31, preview.breaks.size)
        val starts = (listOf(0) + preview.breaks).map(preview.points::get)
        assertTrue("the longest stay", starts.all { it in runs.filterIndexed { i, _ -> i % 2 == 0 }.map(List<LatLon>::first) })
        assertEquals("in order", starts.sortedBy { it.longitude }, starts)
    }

    @Test
    fun aWindingRouteKeepsAtMostSixtyFourPointsAndBothEnds() {
        val origin = LatLon(42.5, -8.8)
        val winding = (0..499).map { GeoMath.offsetMeters(origin, northMeters = if (it % 2 == 0) 0.0 else 30.0 + it, eastMeters = it * 20.0) }

        val simplified = RoutePreview.simplify(winding)

        assertTrue(simplified.size <= 64)
        assertEquals(winding.first(), simplified.first())
        assertEquals(winding.last(), simplified.last())
    }
}
