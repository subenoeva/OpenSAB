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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FileRideStoreRecoveryTest {

    private val rig = TrialRig()

    @get:Rule
    val rigFolder = rig.folder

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

    // ---- Rides on trial when the process dies -------------------------------------------------

    /** The ride on trial of [segment], left by a process that has died. Returns the last instant a session can join it. */
    private suspend fun TestScope.leftWaiting(segment: String = "a"): Long = with(rig) {
        policy = atLeastOneKm
        val process = Process(this@leftWaiting)
        val until = waitingRide(process.store, segment)
        process.die()
        runCurrent()
        until
    }

    private fun TestScope.restart(): FileRideStore = with(rig) { Process(this@restart).store }

    @Test
    fun aRideCutWhileOnTrialIsKept() = runTest {
        with(rig) {
            policy = atLeastOneKm
            val process = Process(this@runTest)
            open(process.store, "a")
            append(process.store, "a", 3)
            process.store.flush()
            assertEquals("id0", holder("a"))
            process.die()

            val store = restart()

            assertEquals(listOf(listOf("a")), store.logged())
            assertEquals(CloseKind.TRUNCATED, store.load("id0")!!.segments.single().document!!.closeKind)
        }
    }

    @Test
    fun aShortRideWhoseWindowPassedWhileDeadGoes() = runTest {
        with(rig) {
            val until = leftWaiting()
            advanceTo(until + 1_001)
            assertEquals("id0", holder("a"))

            val store = restart()

            assertEquals(emptyList<List<String>>(), store.logged())
            assertEquals(emptyList<String>(), onTrial())
            assertFalse(root.resolve("id0").exists())
        }
    }

    @Test
    fun aShortRideWithTimeLeftWaitsAgain() = runTest {
        with(rig) {
            val joined = leftWaiting("a")
            advanceTo(joined - 5 * 60_000)
            val first = Process(this@runTest)
            assertEquals(emptyList<List<String>>(), first.store.logged())
            assertEquals("id0", holder("a"))
            ride(first.store, "b", 6, from = after500m)
            assertEquals(listOf(listOf("a", "b")), first.store.logged())
            first.die()
            advanceTimeBy(20 * 60_000)

            val alone = leftWaiting("c")
            advanceTo(alone - 5 * 60_000)
            val second = restart()
            second.flush()
            advanceTo(alone + 1_000)
            assertEquals("id1", holder("c"))
            advanceTo(alone + 1_001)
            assertNull(holder("c"))
            assertEquals(listOf(listOf("a", "b")), second.logged())
        }
    }

    @Test
    fun offSavedBeforeDyingKeepsARideWhoseWindowPassed() = runTest {
        with(rig) {
            val until = leftWaiting()
            policy = ShortRidePolicy.KeepAll
            advanceTo(until + 1_001)

            assertEquals(listOf(listOf("a")), restart().logged())
        }
    }

    @Test
    fun aStartInTheMiddleOfARestoreDiscardsNothing() = runTest {
        with(rig) {
            val until = leftWaiting()
            policy = ShortRidePolicy.Unsettled
            advanceTo(until + 1_001)

            assertEquals(emptyList<List<String>>(), restart().logged())
            assertEquals("id0", holder("a"))
        }
    }

    /** As the store leaves a second part, [segment], when it dies before looking at the whole ride again. */
    private fun addToFirstRide(segment: String, track: ByteArray, document: SegmentDocument?) {
        val ride = rig.trials.resolve("id0")
        val dir = ride.resolve(segment).apply { mkdirs() }
        dir.resolve("track.bin").writeBytes(track)
        document?.let { dir.resolve("segment.json").writeText(RideJson.encodeSegment(it)) }
        val file = ride.resolve("ride.json")
        val known = RideJson.decodeRide(file.readText())
        file.writeText(RideJson.encodeRide(known.copy(segmentIds = known.segmentIds + segment)))
    }

    @Test
    fun aRideThatGrewJustBeforeDyingIsKept() = runTest {
        with(rig) {
            val until = leftWaiting()
            val fixes = (0..3).map { fixAt(300L + it * 5, east(after500m, it * 100.0), speed = 20.0) }
            addToFirstRide(
                "b",
                fixes.fold(TrackCodec.header(fixes.first().timeMillis)) { bytes, fix -> bytes + TrackCodec.encode(fix) },
                SegmentDocument("b", startMillis = fixes.first().timeMillis, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED, fixCount = 4),
            )
            advanceTo(until + 1_001)

            assertEquals(listOf(listOf("a", "b")), restart().logged())
        }
    }

    @Test
    fun anEmptySegmentDoesNotHideThatTheRideWentOn() = runTest {
        with(rig) {
            val until = leftWaiting()
            addToFirstRide("b", TrackCodec.header(T0), document = null)
            advanceTo(until + 1_001)

            assertEquals(listOf(listOf("a")), restart().logged())
        }
    }

    @Test
    fun aDiscardCutHalfWayIsFinished() = runTest {
        with(rig) {
            val gone = trials.resolve("id9.gone").apply { mkdirs() }
            gone.resolve("ride.json").writeText(RideJson.encodeRide(RideDocument("id9", segmentIds = listOf("a"))))

            assertEquals(emptyList<List<String>>(), restart().logged())
            assertFalse(gone.exists())
        }
    }

    @Test
    fun aRideCutOnItsWayToTheLogGetsThere() = runTest {
        with(rig) {
            val until = leftWaiting()
            assertTrue(trials.resolve("id0/trial.json").delete())
            advanceTo(until + 1_001)

            assertEquals(listOf(listOf("a")), restart().logged())
            assertEquals(emptyList<String>(), onTrial())
        }
    }

    @Test
    fun whatVersionOneFourShowedIsNeverDiscarded() = runTest {
        with(rig) {
            val older = Process(this@runTest)
            ride(older.store, "shown", 3, onTrial = false)
            older.die()
            advanceTimeBy(20 * 60_000)
            leftWaiting()
            advanceTimeBy(24 * 60 * 60_000)

            assertEquals(listOf(listOf("shown")), restart().logged())
            assertEquals(emptyList<String>(), onTrial())
        }
    }

    @Test
    fun oneBrokenTrialDoesNotStopTheOthers() = runTest {
        with(rig) {
            leftWaiting("broken")
            advanceTimeBy(60_000)
            policy = atLeastOneKm
            val process = Process(this@runTest)
            ride(process.store, "a", 3, vehicle = "02:00")
            process.die()
            trials.resolve("id0/ride.json").writeText("""{"id":""")
            advanceTimeBy(60 * 60_000)

            val store = restart()

            assertEquals(emptyList<List<String>>(), store.logged())
            assertNull(holder("a"))
            assertTrue("what cannot be read is not deleted", listOf(root, trials).any { it.resolve("id0/broken/track.bin").exists() })
            ride(store, "next", 20)
            assertEquals(listOf(listOf("next")), store.logged())
        }
    }

    @Test
    fun dyingAfterLosingTheOnlyBatchKeepsTheFirst() = runTest {
        with(rig) {
            policy = atLeastOneKm
            val process = Process(this@runTest)
            val until = waitingRide(process.store)
            advanceTimeBy(60_000)
            open(process.store, "b")
            failing = { _, _ -> 0 }
            append(process.store, "b", 4, from = after500m)
            process.store.flush()
            failing = null
            assertEquals("id0", holder("b"))
            process.die()
            advanceTo(until + 1_001)

            assertEquals(listOf(listOf("a")), restart().logged())
        }
    }
}
