package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the store does when a command meets a segment still recording, or a file it cannot read. */
class FileRideStoreHardeningTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = folder.root.resolve("rides")
    private val origin = LatLon(42.5, -8.8)
    private val day = 86_400_000L
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun FileRideStore.open(segment: String, fromSecond: Long, window: Long = 15 * 60_000L) =
        submit(RideCommand.Open(segment, 1, "F8:55", null, T0 + fromSecond * 1_000, window))

    private fun FileRideStore.fixes(segment: String, fromSecond: Long, count: Int = 10) =
        submit(RideCommand.Append(segment, (0 until count).map { fixAt(fromSecond + it, east(origin, (fromSecond + it) * 10.0), speed = 10.0) }, emptyList()))

    private fun FileRideStore.close(segment: String, atSecond: Long) =
        submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, null, T0 + atSecond * 1_000))

    private fun FileRideStore.ride(segment: String, fromSecond: Long, window: Long = 15 * 60_000L) {
        open(segment, fromSecond, window)
        fixes(segment, fromSecond)
        close(segment, fromSecond + 10)
    }

    @Test
    fun splittingOffTheSegmentBeingRecordedKeepsEveryFixOfIt() = runTest {
        val store = store()
        store.ride("a", 0)
        store.open("b", 60)
        store.fixes("b", 60)
        store.flush()
        val merged = store.rides.value.single()

        store.submit(RideCommand.SplitSegment(merged.id, "b"))
        store.fixes("b", 70)
        store.close("b", 80)
        store.flush()

        val split = store.rides.value.single { it.segmentIds == listOf("b") }
        assertEquals(20, store.load(split.id)!!.segments.single().fixes.size)
        assertNotNull(split.summary)
    }

    @Test
    fun deletingTheRideBeingRecordedRemovesWhatWasRiddenAndKeepsRecordingANewOne() = runTest {
        val store = store()
        store.ride("a", 0)
        store.open("b", 60)
        store.fixes("b", 60)
        store.flush()
        val merged = store.rides.value.single()

        store.submit(RideCommand.Delete(merged.id))
        store.fixes("b", 70)
        store.close("b", 80)
        store.flush()

        assertEquals(listOf(listOf("b")), store.rides.value.map { it.segmentIds })
        assertEquals(20, store.load(store.rides.value.single().id)!!.segments.single().fixes.size)
    }

    @Test
    fun joiningKeepsTheSegmentsInTimeOrder() = runTest {
        val store = store()
        store.ride("a", 0)
        store.ride("b", 60)
        store.ride("c", 120)
        store.flush()
        val merged = store.rides.value.single()
        store.submit(RideCommand.SplitSegment(merged.id, "b"))
        store.flush()
        val split = store.rides.value.single { it.segmentIds == listOf("b") }

        store.submit(RideCommand.JoinWithPrevious(split.id))
        store.flush()

        assertEquals(listOf("a", "b", "c"), store.rides.value.single().segmentIds)
    }

    @Test
    fun anUnreadableRideFileDoesNotStopTheOthersOrNewRides() = runTest {
        root.resolve("broken").apply { mkdirs() }.resolve("ride.json").writeText("")
        val store = store()
        store.ride("a", 0, window = 0)
        store.flush()

        assertEquals(listOf(listOf("a")), store.rides.value.map { it.segmentIds })
    }

    @Test
    fun aBrokenRideFileIsLoggedWithoutItsContent() = runTest {
        root.resolve("broken").apply { mkdirs() }.resolve("ride.json").writeText("""{"id":"broken","notes":"Dinner at Laura's",""")
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sink = com.opensab.logging.LogSink { _, t, message, args ->
            lines += String.format(message.orEmpty(), *args) + t?.stackTraceToString().orEmpty()
        }
        com.opensab.logging.Log.install(sink)
        try {
            store().flush()
        } finally {
            com.opensab.logging.Log.uninstall(sink)
        }

        assertTrue("the failure must leave a trace: $lines", lines.any { "Ride store failed" in it })
        assertTrue("the rider's notes leaked: $lines", lines.none { "Laura" in it })
    }

    @Test
    fun aTrackTooShortForItsHeaderDoesNotStopTheRecoveryOfOtherRides() = runTest {
        val first = store()
        first.open("s", 0, window = 0)
        first.fixes("s", 0)
        first.flush()
        val good = root.listFiles()!!.single { it.isDirectory }
        val broken = root.resolve("broken").apply { mkdirs() }
        broken.resolve("ride.json").writeText(good.resolve("ride.json").readText().replace(good.name, "broken").replace("\"s\"", "\"t\""))
        broken.resolve("t").apply { mkdirs() }.resolve("track.bin").writeBytes(ByteArray(5))

        val recovered = store()
        recovered.flush()

        assertNotNull(recovered.rides.value.single { it.id == good.name }.summary)
    }

    @Test
    fun aRideLeftWithoutASummaryGetsOneOnTheNextStart() = runTest {
        val first = store()
        first.ride("a", 0, window = 0)
        first.flush()
        val id = first.rides.value.single().id
        val file = root.resolve(id).resolve("ride.json")
        file.writeText(RideJson.encodeRide(RideJson.decodeRide(file.readText()).copy(summary = null)))

        val restarted = store()
        restarted.flush()

        assertNotNull(restarted.rides.value.single().summary)
    }

    @Test
    fun aTruncatedSegmentKeepsWhereItEnded() = runTest {
        val first = store()
        first.open("s", 0, window = 0)
        first.fixes("s", 0)
        first.flush()
        val id = root.listFiles()!!.single { it.isDirectory }.name

        val recovered = store()
        recovered.flush()

        val segment = recovered.load(id)!!.segments.single().document!!
        assertNotNull(segment.endLatitude)
        assertNotNull(segment.endLongitude)
    }

    @Test
    fun retentionNeverDeletesTheRideBeingRecorded() = runTest {
        val store = store()
        store.ride("a", 0)
        store.open("b", 60)
        store.fixes("b", 60)
        store.flush()

        store.submit(RideCommand.ApplyRetention(RideRetention.ONE_YEAR, nowMillis = T0 + 1_000 * day))
        store.fixes("b", 70)
        store.close("b", 80)
        store.flush()

        assertTrue(store.rides.value.any { "b" in it.segmentIds })
    }
}
