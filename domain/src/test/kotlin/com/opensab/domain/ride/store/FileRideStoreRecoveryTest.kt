package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.metrics.GapBefore
import com.opensab.domain.ride.referenceRide
import com.opensab.domain.ride.rideResource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileRideStoreRecoveryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = folder.root.resolve("rides")
    private val origin = LatLon(42.5, -8.8)
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun open(segment: String, start: Long = T0) =
        RideCommand.Open(segment, sessionId = 1, vehicleAddress = "F8:55", vehicleName = null, startMillis = start, mergeWindowMillis = 0)

    /** A store that dies after writing fixes: no close ever reaches it. */
    private suspend fun TestScope.dieWhileRecording(fixes: Int): String {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", (0 until fixes).map { fixAt(it.toLong(), east(origin, it * 10.0), speed = 10.0) }, emptyList()))
        store.flush()
        return root.listFiles()!!.single { it.isDirectory }.name
    }

    @Test
    fun aSegmentWithoutItsDocumentIsClosedAsTruncatedAtItsLastFix() = runTest {
        val rideId = dieWhileRecording(fixes = 20)

        val recovered = store()
        recovered.flush()

        val segment = recovered.load(rideId)!!.segments.single().document!!
        assertEquals(CloseKind.TRUNCATED, segment.closeKind)
        assertEquals(T0 + 19_000, segment.endMillis)
        assertEquals(190.0, recovered.rides.value.single().summary!!.distanceMeters, 0.5)
    }

    /** Dies paused, and with [after] more fixes if it got to resume. */
    private suspend fun TestScope.dieAfterPausing(after: Int): String {
        val store = store()
        store.submit(open("s"))
        store.submit(RideCommand.Append("s", (0 until 10).map { fixAt(it.toLong(), east(origin, it * 10.0), speed = 10.0) }, emptyList()))
        store.submit(RideCommand.Append("s", emptyList(), listOf(RideEvent.Marker(T0 + 10_000, null, null, MarkerKind.RIDER_PAUSED, fixIndex = 10))))
        if (after > 0) store.submit(RideCommand.Append("s", (0 until after).map { fixAt(100L + it, east(origin, 5_000 + it * 10.0), speed = 10.0) }, emptyList()))
        store.flush()
        return root.listFiles()!!.single { it.isDirectory }.name
    }

    @Test
    fun aRideCutByTheProcessWhilePausedIsRecovered() = runTest {
        val rideId = dieAfterPausing(after = 0)

        val recovered = store()
        recovered.flush()

        val ride = recovered.load(rideId)!!
        assertEquals(CloseKind.TRUNCATED, ride.segments.single().document!!.closeKind)
        assertEquals(T0 + 9_000, ride.segments.single().document!!.endMillis)
        assertEquals(listOf(GapBefore.NONE), ride.pieces.map { it.gap })
        assertEquals(90.0, ride.document.summary!!.distanceMeters, 0.5)
    }

    @Test
    fun aCutBeforeTheProcessDiedIsKept() = runTest {
        val rideId = dieAfterPausing(after = 5)

        val recovered = store()
        recovered.flush()

        val ride = recovered.load(rideId)!!
        assertEquals(listOf(10, 5), ride.pieces.map { it.fixes.size })
        assertEquals(130.0, ride.document.summary!!.distanceMeters, 0.5)
    }

    @Test
    fun aHalfWrittenRecordIsCutOffTheTrack() = runTest {
        val rideId = dieWhileRecording(fixes = 3)
        val track = root.resolve(rideId).resolve("s").resolve("track.bin")
        track.appendBytes(ByteArray(7))

        store().flush()

        assertEquals(TrackCodec.HEADER_SIZE + 3L * TrackCodec.RECORD_SIZE, track.length())
    }

    @Test
    fun aTruncatedSegmentWithoutFixesIsDropped() = runTest {
        val rideId = dieWhileRecording(fixes = 1)
        val track = root.resolve(rideId).resolve("s").resolve("track.bin")
        track.writeBytes(track.readBytes().copyOf(TrackCodec.HEADER_SIZE))

        val recovered = store()
        recovered.flush()

        assertEquals(emptyList<RideDocument>(), recovered.rides.value)
    }

    @Test
    fun recoveryRunsBeforeTheNextSegmentOpens() = runTest {
        val rideId = dieWhileRecording(fixes = 5)

        val next = store()
        next.submit(open("t", start = T0 + 60_000))
        next.submit(RideCommand.Append("t", listOf(fixAt(60, origin)), emptyList()))
        next.flush()

        assertTrue(root.resolve(rideId).resolve("s").resolve("segment.json").exists())
    }

    @Test
    fun aVersionFiveSummaryIsNotRebuilt() = runTest {
        val ride = root.resolve("old-ride")
        val segment = ride.resolve("s1").apply { mkdirs() }
        // Not what the track measures, so a rebuilt summary would show.
        ride.resolve("ride.json").writeText(rideResource("ride-v5.json").replaceFirst("\"distanceMeters\": 2640.2663147223066", "\"distanceMeters\": 2641.0"))
        segment.resolve("segment.json").writeText(
            """{"id":"s1","sessionId":7,"startMillis":$T0,"endMillis":${T0 + 180_000},"closeKind":"SESSION_CLOSED","closeReason":"DISCONNECT","fixCount":4}""",
        )
        segment.resolve("track.bin").writeBytes(referenceRide.fold(TrackCodec.header(T0)) { bytes, fix -> bytes + TrackCodec.encode(fix) })

        val store = store()
        store.flush()

        assertEquals(2_641.0, store.rides.value.single().summary!!.distanceMeters, 0.0)
    }

    @Test
    fun anUnreadableTrackMarksTheRideUnsupportedAndKeepsIt() = runTest {
        val rideId = dieWhileRecording(fixes = 5)
        val track = root.resolve(rideId).resolve("s").resolve("track.bin")
        track.writeBytes(track.readBytes().also { it[4] = 9 })

        val recovered = store()
        recovered.flush()

        assertTrue(recovered.rides.value.single().unsupported)
        assertTrue(track.exists())
    }
}
