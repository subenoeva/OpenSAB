package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.metrics.GapBefore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class FileRideStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val origin = LatLon(42.5, -8.8)
    private var nextId = 0

    private fun TestScope.store(root: File = folder.root.resolve("rides")) =
        FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun open(segment: String, start: Long = T0, window: Long = 15 * 60_000L, vehicle: String = "F8:55") =
        RideCommand.Open(segment, sessionId = 1, vehicleAddress = vehicle, vehicleName = "CB650R", startMillis = start, mergeWindowMillis = window)

    private fun riding(fromSecond: Long, count: Int, start: LatLon = origin): List<Fix> =
        (0 until count).map { fixAt(fromSecond + it, east(start, it * 10.0), speed = 10.0) }

    @Test
    fun aClosedSegmentLeavesItsTrackItsDocumentAndTheRideSummary() = runTest {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", riding(0, 10), emptyList()))
        store.submit(RideCommand.Append("s", riding(10, 10, east(origin, 100.0)), listOf(RideEvent.Marker(T0 + 5_000, null, null, MarkerKind.CALL_INCOMING))))
        store.submit(RideCommand.Append("s", riding(20, 10, east(origin, 200.0)), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, "DISCONNECT", T0 + 30_000))
        store.flush()

        val ride = store.rides.value.single()
        val dir = folder.root.resolve("rides/${ride.id}/s")
        assertEquals(TrackCodec.HEADER_SIZE + 30 * TrackCodec.RECORD_SIZE.toLong(), dir.resolve("track.bin").length())
        assertEquals(CloseKind.SESSION_CLOSED, RideJson.decodeSegment(dir.resolve("segment.json").readText()).closeKind)
        assertEquals(1, dir.resolve("events.ndjson").readLines().size)
        assertEquals(290.0, ride.summary!!.distanceMeters, 0.5)
        assertEquals("CB650R", ride.vehicleName)
    }

    @Test
    fun closingASegmentWithFixesAnnouncesTheSavedRide() = runTest {
        val store = store()
        val saved = mutableListOf<RideDocument>()
        backgroundScope.launch { store.saved.collect { saved += it } }
        runCurrent()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", riding(0, 10), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 10_000))
        store.submit(open("empty", start = T0 + 20_000))
        store.submit(RideCommand.Close("empty", CloseKind.SESSION_CLOSED, null, T0 + 21_000))
        store.flush()
        runCurrent()

        assertEquals(listOf(store.rides.value.single().id), saved.map { it.id })
        assertEquals(90.0, saved.single().summary!!.distanceMeters, 0.5)
    }

    /** 10 fixes from [fromSecond], 10 m apart, [meters] east of the origin. */
    private fun tenFixes(fromSecond: Long, meters: Double) = (0 until 10).map { fixAt(fromSecond + it, east(origin, meters + it * 10.0), speed = 10.0) }

    private fun pause(second: Long, fixIndex: Int) = RideEvent.Marker(T0 + second * 1_000, null, null, MarkerKind.RIDER_PAUSED, fixIndex = fixIndex)

    @Test
    fun aPausedRideIsSavedWithoutItsPause() = runTest {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", tenFixes(0, 0.0), emptyList()))
        store.submit(RideCommand.Append("s", emptyList(), listOf(pause(10, fixIndex = 10))))
        store.submit(RideCommand.Append("s", tenFixes(700, 5_000.0), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 710_000))
        store.flush()

        val ride = store.rides.value.single()
        assertEquals(180.0, ride.summary!!.distanceMeters, 0.5)
        assertEquals(18_000L, ride.summary!!.durationMillis)
        assertEquals(1, ride.summary!!.previewBreaks.size)
        assertEquals("the motorcycle did ride it", 5_090.0, ride.mileage.single().meters, 0.5)
        assertEquals(listOf(GapBefore.NONE to 10, GapBefore.PAUSE to 10), store.load(ride.id)!!.pieces.map { it.gap to it.fixes.size })
    }

    @Test
    fun theRideSurvivesARestartOfTheStore() = runTest {
        val first = store()
        first.submit(open("s"))
        first.submit(RideCommand.Append("s", riding(0, 5), emptyList()))
        first.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 5_000))
        first.flush()

        val second = store()
        second.flush()

        assertEquals(first.rides.value, second.rides.value)
        assertEquals(5, second.load(second.rides.value.single().id)!!.segments.single().fixes.size)
    }

    @Test
    fun aSegmentWithoutFixesLeavesNothing() = runTest {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", emptyList(), listOf(RideEvent.Marker(T0, null, null, MarkerKind.LOCATION_NEEDS_APP))))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 60_000))
        store.flush()

        assertEquals(emptyList<RideDocument>(), store.rides.value)
        assertFalse(folder.root.resolve("rides").listFiles().orEmpty().any { it.isDirectory })
    }

    @Test
    fun anAppendAfterTheCloseIsIgnored() = runTest {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", riding(0, 3), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 3_000))
        store.submit(RideCommand.Append("s", riding(3, 3), emptyList()))
        store.flush()

        assertEquals(3, store.load(store.rides.value.single().id)!!.segments.single().fixes.size)
    }

    @Test
    fun theStoreWritesOnlyUnderItsRoot() = runTest {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", riding(0, 3), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 3_000))
        store.flush()

        assertEquals(listOf("rides"), folder.root.list()!!.toList())
        assertTrue(store.rides.value.isNotEmpty())
    }
}
