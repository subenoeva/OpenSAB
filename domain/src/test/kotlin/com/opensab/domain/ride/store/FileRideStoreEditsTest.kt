package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.metrics.GapBefore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileRideStoreEditsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = folder.root.resolve("rides")
    private val origin = LatLon(42.5, -8.8)
    private val day = 86_400_000L
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun FileRideStore.ride(segment: String, startMillis: Long) {
        val second = (startMillis - T0) / 1_000
        submit(RideCommand.Open(segment, 1, "F8:55", null, startMillis, 0))
        submit(RideCommand.Append(segment, (0 until 5).map { fixAt(second + it, east(origin, it * 10.0), speed = 10.0) }, emptyList()))
        submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, null, startMillis + 5_000))
    }

    @Test
    fun oneYearRetentionDeletesTheRideOfThirteenMonthsAgoButNotTheFavourite() = runTest {
        val store = store()
        store.ride("old", T0)
        store.ride("oldFavourite", T0 + 1_000_000)
        store.ride("recent", T0 + 300 * day)
        store.flush()
        val favourite = store.rides.value.single { it.segmentIds == listOf("oldFavourite") }
        store.submit(RideCommand.SetFavorite(favourite.id, true))

        store.submit(RideCommand.ApplyRetention(RideRetention.ONE_YEAR, nowMillis = T0 + 395 * day))
        store.flush()

        assertEquals(listOf(listOf("recent"), listOf("oldFavourite")), store.rides.value.map { it.segmentIds })
    }

    @Test
    fun foreverKeepsEverything() = runTest {
        val store = store()
        store.ride("old", T0)
        store.submit(RideCommand.ApplyRetention(RideRetention.FOREVER, nowMillis = T0 + 3_650 * day))
        store.flush()

        assertEquals(1, store.rides.value.size)
    }

    /** 10 fixes from [fromSecond], 10 m apart, [meters] east of the origin. */
    private fun tenFixes(fromSecond: Long, meters: Double) = (0 until 10).map { fixAt(fromSecond + it, east(origin, meters + it * 10.0), speed = 10.0) }

    private fun pause(second: Long, fixIndex: Int) = RideEvent.Marker(T0 + second * 1_000, null, null, MarkerKind.RIDER_PAUSED, fixIndex = fixIndex)

    /** Paused in the middle, with 5 km ridden meanwhile. */
    private fun FileRideStore.pausedSegment(segment: String, fromSecond: Long, meters: Double, close: Boolean = true) {
        submit(RideCommand.Open(segment, 1, "F8:55", null, T0 + fromSecond * 1_000, 15 * 60_000L))
        submit(RideCommand.Append(segment, tenFixes(fromSecond, meters), listOf(pause(fromSecond + 10, fixIndex = 10))))
        submit(RideCommand.Append(segment, tenFixes(fromSecond + 100, meters + 5_000), emptyList()))
        if (close) submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, null, T0 + (fromSecond + 110) * 1_000))
    }

    @Test
    fun joiningAndSplittingKeepEachCutInItsSegment() = runTest {
        val store = store()
        store.pausedSegment("a", 0, 0.0)
        store.pausedSegment("b", 1_300, 0.0)
        store.flush()
        assertEquals(2, store.rides.value.size)

        store.submit(RideCommand.JoinWithPrevious(store.rides.value.first().id))
        store.flush()

        val joined = store.rides.value.single()
        assertEquals(
            listOf(GapBefore.NONE, GapBefore.PAUSE, GapBefore.IGNITION_OFF, GapBefore.PAUSE),
            store.load(joined.id)!!.pieces.map { it.gap },
        )
        assertEquals(360.0, joined.summary!!.distanceMeters, 0.5)

        store.submit(RideCommand.SplitSegment(joined.id, "b"))
        store.flush()

        for (ride in store.rides.value) {
            assertEquals(listOf(10, 10), store.load(ride.id)!!.pieces.map { it.fixes.size })
            assertEquals(180.0, ride.summary!!.distanceMeters, 0.5)
        }
    }

    @Test
    fun deletingAPausedRideKeepsTheCutOfWhatIsStillRecorded() = runTest {
        val store = store()
        store.submit(RideCommand.Open("s", 1, "F8:55", null, T0, 0))
        store.submit(RideCommand.Append("s", tenFixes(0, 0.0), listOf(pause(10, fixIndex = 10))))
        store.flush()
        val shown = store.load("id0")!!.document.id

        store.submit(RideCommand.Delete(shown))
        store.submit(RideCommand.Append("s", tenFixes(700, 5_000.0), emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, T0 + 710_000))
        store.flush()

        val ride = store.rides.value.single()
        assertTrue(ride.id != shown)
        assertEquals(listOf(GapBefore.NONE, GapBefore.PAUSE), store.load(ride.id)!!.pieces.map { it.gap })
        assertEquals(180.0, ride.summary!!.distanceMeters, 0.5)
    }

    @Test
    fun anOpenSegmentDoesNotCountInTheSummary() = runTest {
        val store = store()
        store.pausedSegment("a", 0, 0.0)
        store.pausedSegment("b", 200, 5_100.0)
        store.pausedSegment("c", 400, 10_200.0, close = false)
        store.flush()
        val id = store.rides.value.single().id

        store.submit(RideCommand.SplitSegment(id, "b")) // Summarises both again.
        store.flush()

        val recording = store.rides.value.single { it.id == id }
        assertEquals(listOf("a", "c"), recording.segmentIds)
        assertEquals(20, store.load(id)!!.segments.last().fixes.size)
        with(recording.summary!!) {
            assertEquals(180.0, distanceMeters, 0.5)
            assertEquals(18_000L, durationMillis)
            assertEquals(T0 + 109_000, endMillis)
            assertEquals(2, previewLines().size)
        }

        store.submit(RideCommand.Close("c", CloseKind.SESSION_CLOSED, null, T0 + 510_000))
        store.flush()

        assertEquals(360.0, store.rides.value.single { it.id == id }.summary!!.distanceMeters, 0.5)
    }

    @Test
    fun deletingARideRemovesItsDirectory() = runTest {
        val store = store()
        store.ride("a", T0)
        store.flush()
        val id = store.rides.value.single().id

        store.submit(RideCommand.Delete(id))
        store.flush()

        assertEquals(emptyList<RideDocument>(), store.rides.value)
        assertFalse(root.resolve(id).exists())
    }

    @Test
    fun deletingEverythingEmptiesTheRoot() = runTest {
        val store = store()
        store.ride("a", T0)
        store.ride("b", T0 + day)
        store.submit(RideCommand.DeleteAll)
        // Only distances wait to be counted; whoever counts them says so.
        store.flush()
        assertEquals(listOf("mileage.ndjson"), root.list().orEmpty().toList())
        store.submit(RideCommand.MileageTaken(store.pendingMileage.value))
        store.flush()

        assertEquals(emptyList<RideDocument>(), store.rides.value)
        assertEquals(0, root.listFiles().orEmpty().size)
    }

    @Test
    fun renameNotesAndFavouriteAreKept() = runTest {
        val store = store()
        store.ride("a", T0)
        store.flush()
        val id = store.rides.value.single().id

        store.submit(RideCommand.Rename(id, "Costa da Morte"))
        store.submit(RideCommand.SetNotes(id, "Viento fuerte"))
        store.submit(RideCommand.SetFavorite(id, true))
        store.flush()

        val ride = store()
        ride.flush()
        with(ride.rides.value.single()) {
            assertEquals("Costa da Morte", title)
            assertEquals("Viento fuerte", notes)
            assertTrue(favorite)
        }
    }

    @Test
    fun aSummaryFromAnOlderVersionIsRebuiltWhenTheStoreStarts() = runTest {
        val store = store()
        store.ride("a", T0)
        store.flush()
        val id = store.rides.value.single().id
        val file = root.resolve(id).resolve("ride.json")
        val stale = RideJson.decodeRide(file.readText()).let { it.copy(summary = it.summary!!.copy(summaryVersion = 0, distanceMeters = 1.0)) }
        file.writeText(RideJson.encodeRide(stale))

        val restarted = store()
        restarted.flush()

        with(restarted.rides.value.single().summary!!) {
            assertEquals(RideSummarizer.VERSION, summaryVersion)
            assertEquals(40.0, distanceMeters, 0.5)
        }
    }
}
