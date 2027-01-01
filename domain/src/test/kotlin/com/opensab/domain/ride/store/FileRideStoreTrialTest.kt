package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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
class FileRideStoreTrialTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val origin = LatLon(42.5, -8.8)
    private val root get() = folder.root.resolve("rides")
    private val trials get() = root.resolve(".trials")
    private var nextId = 0

    /** How far the phone's clock is from the virtual time, to make a timer early or late. */
    private var skewMillis = 0L
    private fun TestScope.clock() = T0 + testScheduler.currentTime + skewMillis

    /** A store that can die: its timers die with it. */
    private inner class Process(scope: TestScope) {
        private val job = SupervisorJob(scope.backgroundScope.coroutineContext.job)
        val store = FileRideStore(root, CoroutineScope(scope.backgroundScope.coroutineContext + job)) { "id${nextId++}" }
        fun die() = job.cancel()
    }

    private fun TestScope.open(
        store: FileRideStore,
        id: String,
        window: Long = 15 * 60_000L,
        start: Long = clock(),
        vehicle: String = "F8:55",
        onTrial: Boolean = true,
        byRider: Boolean = false,
    ) = store.submit(RideCommand.Open(id, 1, vehicle, null, start, window, startsNewRide = byRider, onTrial = onTrial))

    /** [hundreds] hundred metres, a fix each 100 m. */
    private fun TestScope.append(store: FileRideStore, id: String, hundreds: Int, from: LatLon = origin) =
        store.submit(
            RideCommand.Append(id, (0..hundreds).map { fixAt((clock() - T0) / 1_000 + it * 5, east(from, it * 100.0), speed = 20.0) }, emptyList())
        )

    private fun TestScope.close(store: FileRideStore, id: String, canBeShort: Boolean = true, kind: CloseKind = CloseKind.SESSION_CLOSED) =
        store.submit(RideCommand.Close(id, kind, null, clock(), canBeShort))

    /** Everything handed to [FileRideStore.saved] from now on. */
    private fun TestScope.listen(store: FileRideStore): List<RideDocument> = mutableListOf<RideDocument>().also { heard ->
        backgroundScope.launch { store.saved.collect { heard += it } }
        runCurrent()
    }

    /** The segments of each ride in the log, oldest first. */
    private suspend fun FileRideStore.logged(): List<List<String>> {
        flush()
        return rides.value.reversed().map { it.segmentIds }
    }

    /** The folders under `.trials`, the ones on their way out too. */
    private fun onTrial(): List<String> = trials.listFiles().orEmpty().map { it.name }.sorted()

    private suspend fun FileRideStore.fixes(rideId: String): Int = load(rideId)!!.segments.sumOf { it.fixes.size }

    @Test
    fun aRideBeingRecordedOnTrialIsNotInTheLog() = runTest {
        val store = Process(this).store
        open(store, "a")
        append(store, "a", 2)

        assertEquals(emptyList<List<String>>(), store.logged())
        assertTrue(trials.resolve("id0/ride.json").exists())
        assertFalse(root.resolve("id0").exists())
    }

    @Test
    fun aRideOnTrialDoesNotShowWhenTheListIsMadeAgain() = runTest {
        val store = Process(this).store
        open(store, "v", onTrial = false)
        append(store, "v", 2)
        close(store, "v")
        open(store, "a", window = 0)
        append(store, "a", 2)
        store.submit(RideCommand.Rename("id0", "Costa"))

        assertEquals(listOf(listOf("v")), store.logged())
        assertEquals("Costa", store.rides.value.single().title)
        assertEquals(listOf("id1"), onTrial())
    }

    @Test
    fun aRideOnTrialCannotBeLoadedByItsId() = runTest {
        val store = Process(this).store
        open(store, "a")
        append(store, "a", 2)
        assertNull(store.load("id0"))

        close(store, "a")

        val segment = store.load("id0")!!.segments.single()
        assertEquals("a", segment.document!!.id)
        assertEquals(3, segment.fixes.size)
    }

    @Test
    fun aKeptRideMovesWholeToTheLog() = runTest {
        val store = Process(this).store
        val saved = listen(store)
        open(store, "a")
        append(store, "a", 2)
        store.flush()
        assertEquals(listOf("id0"), onTrial())

        close(store, "a")

        assertEquals(listOf(listOf("a")), store.logged())
        runCurrent()
        assertEquals(emptyList<String>(), onTrial())
        listOf("ride.json", "a/track.bin", "a/segment.json").forEach { assertTrue(it, root.resolve("id0").resolve(it).isFile) }
        assertEquals(listOf("id0"), saved.map { it.id })
    }

    @Test
    fun aRideNotOnTrialIsWrittenWhereItAlwaysWas() = runTest {
        val store = Process(this).store
        open(store, "a", onTrial = false)
        append(store, "a", 2)
        store.flush()
        assertTrue(root.resolve("id0/ride.json").exists())
        close(store, "a")

        assertEquals(listOf(listOf("a")), store.logged())
        assertFalse(trials.exists())
    }

    @Test
    fun aSessionWithoutAFixLeavesNothingOnTrial() = runTest {
        val store = Process(this).store
        open(store, "a")
        close(store, "a")
        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(emptyList<String>(), onTrial())

        open(store, "b")
        advanceTimeBy(121_000)
        store.flush()
        assertEquals("it got its folder by time alone", listOf("id0"), onTrial())
        close(store, "b")

        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun theNextSessionContinuesARideOnTrial() = runTest {
        val first = Process(this)
        open(first.store, "a")
        append(first.store, "a", 2)
        first.store.flush()
        first.die()
        advanceTimeBy(5 * 60_000)

        val store = Process(this).store
        open(store, "b")
        append(store, "b", 2)
        close(store, "b")

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }

    @Test
    fun deletingEverythingKeepsRecordingWhatWasHidden() = runTest {
        val store = Process(this).store
        open(store, "a")
        append(store, "a", 3)
        store.flush()
        assertEquals(listOf("id0"), onTrial())
        store.submit(RideCommand.DeleteAll)
        store.flush()
        assertEquals(emptyList<String>(), onTrial())

        advanceTimeBy(60_000)
        append(store, "a", 3, from = east(origin, 400.0))
        close(store, "a")

        assertEquals(listOf(listOf("a")), store.logged())
        assertEquals(8, store.fixes(store.rides.value.single().id))
    }

    @Test
    fun deletingAVisibleRideMidRecordingKeepsTheRest() = runTest {
        val store = Process(this).store
        open(store, "a", onTrial = false)
        append(store, "a", 3)
        advanceTimeBy(60_000)
        close(store, "a")
        advanceTimeBy(60_000)
        open(store, "b")
        append(store, "b", 2)
        store.flush()
        assertEquals("it joined the visible one", emptyList<String>(), onTrial())

        store.submit(RideCommand.Delete("id0"))
        close(store, "b")

        assertEquals(listOf(listOf("b")), store.logged())
    }

    /** The folders 1.4.0 takes for rides, as it looked for them. */
    private fun seenByVersionOneFour(): List<String> = root.listFiles().orEmpty()
        .filter { it.isDirectory && it.name != "mileage.ndjson" && it.name != "merge-barrier.json" && !it.name.startsWith(".import-") }
        .filter { it.resolve("ride.json").exists() }
        .map { it.name }

    @Test
    fun versionOneFourDoesNotSeeARideOnTrial() = runTest {
        val store = Process(this).store
        open(store, "a")
        append(store, "a", 2)
        store.flush()
        assertEquals(listOf("id0"), onTrial())
        assertEquals(emptyList<String>(), seenByVersionOneFour())

        open(store, "v", window = 0, onTrial = false)
        append(store, "v", 2)
        store.flush()

        assertEquals(listOf("id1"), seenByVersionOneFour())
    }
}
