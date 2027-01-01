package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import kotlinx.coroutines.CompletableDeferred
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
import java.io.File
import java.io.IOException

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

    /** Every ride is kept unless a test says otherwise, so the ones about where a ride lives do not depend on the filter. */
    private var policy: ShortRidePolicy = ShortRidePolicy.KeepAll
    private var ask: suspend () -> ShortRidePolicy = { policy }
    private val atLeastOneKm = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 15 * 60_000L)

    /** A store that can die: its timers die with it. */
    private inner class Process(scope: TestScope) {
        private val job = SupervisorJob(scope.backgroundScope.coroutineContext.job)
        val store = FileRideStore(
            root,
            CoroutineScope(scope.backgroundScope.coroutineContext + job),
            now = { scope.clock() },
            shortRides = { ask() },
        ) { "id${nextId++}" }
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

    /** A whole ride of a minute. Checks that it is out of the log until it closes, unless it is not [hidden]. */
    private suspend fun TestScope.ride(
        store: FileRideStore,
        id: String,
        hundreds: Int,
        from: LatLon = origin,
        window: Long = 15 * 60_000L,
        vehicle: String = "F8:55",
        onTrial: Boolean = true,
        byRider: Boolean = false,
        canBeShort: Boolean = true,
        kind: CloseKind = CloseKind.SESSION_CLOSED,
        hidden: Boolean = onTrial,
    ) {
        open(store, id, window, vehicle = vehicle, onTrial = onTrial, byRider = byRider)
        append(store, id, hundreds, from)
        advanceTimeBy(60_000)
        store.flush()
        assertEquals("$id is on trial", hidden, onTrial().any { trials.resolve(it).resolve(id).isDirectory })
        close(store, id, canBeShort, kind)
        store.flush()
    }

    private fun trial(rideId: String): RideTrial? =
        trials.resolve(rideId).resolve("trial.json").takeIf { it.exists() }?.let { RideJson.decodeTrial(it.readText()) }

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

    // ---- Judged when the session closes -------------------------------------------------------

    @Test
    fun aShortRideStaysOutOfTheLog() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val saved = listen(store)
        ride(store, "a", 5)

        assertEquals(emptyList<List<String>>(), store.logged())
        runCurrent()
        assertEquals(emptyList<RideDocument>(), saved)
        assertEquals(RideTrial(listOf("a"), clock() + 15 * 60_000), trial("id0"))
    }

    @Test
    fun aRideAtTheMinimumIsKeptAndOneJustUnderIsNot() = runTest {
        val store = Process(this).store
        ride(store, "measured", 5, window = 0)
        val meters = store.load("id0")!!.document.summary!!.distanceMeters

        policy = ShortRidePolicy.AtLeast(meters, 15 * 60_000)
        ride(store, "a", 5, window = 0)
        assertEquals(listOf(listOf("measured"), listOf("a")), store.logged())

        policy = ShortRidePolicy.AtLeast(meters + 0.01, 15 * 60_000)
        ride(store, "b", 5, window = 0)
        assertEquals(listOf(listOf("measured"), listOf("a")), store.logged())
        assertEquals(listOf("id2"), onTrial())
    }

    @Test
    fun twoShortPartsThatReachTheMinimumAreOneRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val saved = listen(store)
        ride(store, "a", 6)
        advanceTimeBy(5 * 60_000)
        ride(store, "b", 6, from = east(origin, 600.0))

        assertEquals(listOf(listOf("a", "b")), store.logged())
        runCurrent()
        assertEquals(1_200.0, saved.single().summary!!.distanceMeters, 5.0)
    }

    @Test
    fun aShortPartAddedToAKeptRideChangesNothing() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "a", 20)
        assertEquals(listOf(listOf("a")), store.logged())
        advanceTimeBy(5 * 60_000)
        ride(store, "b", 2, from = east(origin, 2_000.0), hidden = false)

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }

    @Test
    fun withNoJoinWindowAShortRideGoesAtOnce() = runTest {
        policy = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 0)
        val store = Process(this).store
        ride(store, "a", 5, window = 0)

        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(emptyList<String>(), onTrial())
        assertEquals(500.0, store.pendingMileage.value.single().meters, 1.0)
    }

    @Test
    fun offSavedBeforeTheCloseIsHandledKeepsTheRide() = runTest {
        policy = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 0)
        val reading = CompletableDeferred<Unit>()
        ask = { reading.await(); policy }
        val store = Process(this).store
        val saved = listen(store)
        open(store, "a", window = 0)
        append(store, "a", 5)
        advanceTimeBy(60_000)
        store.flush()
        assertEquals(listOf("id0"), onTrial())
        close(store, "a")
        runCurrent()

        policy = ShortRidePolicy.KeepAll
        reading.complete(Unit)

        assertEquals(listOf(listOf("a")), store.logged())
        runCurrent()
        assertEquals(1, saved.size)
    }

    @Test
    fun aCloseDuringARestoreKeepsTheRide() = runTest {
        policy = ShortRidePolicy.Unsettled
        val store = Process(this).store
        ride(store, "a", 5, window = 0)
        assertEquals(listOf(listOf("a")), store.logged())

        ask = { throw IOException("the settings cannot be read") }
        ride(store, "b", 5, window = 0)
        assertEquals(listOf(listOf("a"), listOf("b")), store.logged())
    }

    @Test
    fun aRideTheRiderStartedOrEndedIsKept() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "started", 3, window = 0, onTrial = false, byRider = true, canBeShort = false)
        assertEquals(listOf(listOf("started")), store.logged())
        advanceTimeBy(5 * 60_000)
        ride(store, "after", 3, hidden = false)
        assertEquals(listOf(listOf("started", "after")), store.logged())

        advanceTimeBy(20 * 60_000)
        ride(store, "ended", 3, canBeShort = false, kind = CloseKind.RIDER_ENDED)
        advanceTimeBy(20 * 60_000)
        ride(store, "battery", 3, canBeShort = false, kind = CloseKind.LOW_BATTERY)

        assertEquals(listOf(listOf("started", "after"), listOf("ended"), listOf("battery")), store.logged())
    }

    /** A short ride, with a second part under way when [damage] happens to the folder of the first. */
    private suspend fun TestScope.isKeptAfter(store: FileRideStore, damage: (File) -> Unit) {
        val ride = "id$nextId"
        ride(store, "$ride-a", 3)
        assertEquals(listOf("$ride-a"), trial(ride)?.judged)
        advanceTimeBy(60_000)
        open(store, "$ride-b")
        append(store, "$ride-b", 3)
        store.flush()
        assertEquals(listOf(ride), onTrial())
        damage(trials.resolve(ride).resolve("$ride-a"))
        advanceTimeBy(60_000)
        close(store, "$ride-b")

        assertTrue("$ride is kept", listOf("$ride-a", "$ride-b") in store.logged())
        assertEquals(emptyList<String>(), onTrial())
        advanceTimeBy(20 * 60_000)
    }

    @Test
    fun aSegmentFileThatIsMissingOrBrokenKeepsTheRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        isKeptAfter(store) { assertTrue(it.resolve("segment.json").delete()) }
        isKeptAfter(store) { it.resolve("segment.json").writeText("""{"id":""") }
    }

    @Test
    fun aTrackThatIsMissingCutOrShortKeepsTheRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        fun File.cut(bytes: Int) = writeBytes(readBytes().dropLast(bytes).toByteArray())
        isKeptAfter(store) { assertTrue(it.resolve("track.bin").delete()) }
        isKeptAfter(store) { it.resolve("track.bin").cut(10) }
        isKeptAfter(store) { it.resolve("track.bin").cut(TrackCodec.RECORD_SIZE) }
    }

    @Test
    fun aStrayFolderOrACorruptEventKeepsTheRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        isKeptAfter(store) { assertTrue(it.resolveSibling("stray").mkdir()) }
        isKeptAfter(store) { it.resolve("events.ndjson").writeText("{x\n") }
    }

    @Test
    fun aRideIsKeptWithNobodyListening() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "a", 20, window = 0)
        assertEquals(listOf(listOf("a")), store.logged())

        val saved = listen(store)
        ride(store, "b", 20, window = 0)
        store.flush()
        runCurrent()
        assertEquals(listOf(listOf("b")), saved.map { it.segmentIds })
    }

    @Test
    fun aRideThatCannotBeCountedIsNotDiscarded() = runTest {
        policy = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 0)
        assertTrue(root.resolve("mileage.ndjson/taken").mkdirs())
        val store = Process(this).store
        ride(store, "a", 5, window = 0)

        assertEquals(emptyList<List<String>>(), store.logged())
        listOf("ride.json", "a/track.bin", "a/segment.json").forEach { assertTrue(it, trials.resolve("id0").resolve(it).isFile) }
        assertEquals(emptySet<RideRefusal>(), store.refused.value)
    }

    private fun contents(dir: File): Map<String, List<Byte>> =
        dir.walk().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes().toList() }

    @Test
    fun joiningByHandSkipsARideOnTrial() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "a", 20, window = 0, onTrial = false)
        advanceTimeBy(2 * 60_000)
        ride(store, "short", 5, window = 0)
        advanceTimeBy(2 * 60_000)
        ride(store, "b", 20, window = 0, onTrial = false)
        assertEquals(listOf(listOf("a"), listOf("b")), store.logged())
        val hidden = contents(trials.resolve("id1"))
        assertTrue(clock() < trial("id1")!!.untilMillis)

        store.submit(RideCommand.JoinWithPrevious("id2"))

        assertEquals(listOf(listOf("a", "b")), store.logged())
        assertEquals(hidden, contents(trials.resolve("id1")))
    }

    @Test
    fun anImportLeavesARideOnTrialAlone() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "a", 5)
        val hidden = contents(trials.resolve("id0"))

        val fixes = (0..9).map { fixAt(it * 5L, east(origin, it * 100.0), speed = 20.0) }
        val segment = SegmentDocument("s", startMillis = T0, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED)
        store.commit(store.stage(sequenceOf(RideToImport(RideDocument("imported", segmentIds = listOf("s")), listOf(SegmentToImport(segment, fixes, emptyList()))))))

        assertEquals(listOf(listOf("s")), store.logged())
        assertEquals(hidden, contents(trials.resolve("id0")))
    }

    /** Something takes the place of the next ride in the log, so it cannot be moved there. */
    private fun block(): File {
        val obstacle = root.resolve("id$nextId")
        assertTrue(obstacle.mkdirs())
        obstacle.resolve("taken").writeText("x")
        return obstacle
    }

    private fun isHiddenAndKept(ride: String, vararg segments: String) {
        assertEquals(listOf(ride), onTrial())
        val dir = trials.resolve(ride)
        assertFalse(dir.resolve("trial.json").exists())
        assertEquals(segments.toList(), dir.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted())
    }

    @Test
    fun aKeptRideThatCouldNotBeMovedIsNotJudgedAgain() = runTest {
        for (judge in listOf(ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 0), atLeastOneKm)) {
            policy = judge
            val process = Process(this)
            val store = process.store
            val saved = listen(store)
            val before = store.logged()
            val ride = "id$nextId"
            val obstacle = block()
            ride(store, "$ride-a", 3, canBeShort = false)
            isHiddenAndKept(ride, "$ride-a")
            advanceTimeBy(5 * 60_000)
            ride(store, "$ride-b", 3)
            isHiddenAndKept(ride, "$ride-a", "$ride-b")
            advanceTimeBy(5 * 60_000)
            ride(store, "$ride-c", 3)
            isHiddenAndKept(ride, "$ride-a", "$ride-b", "$ride-c")
            runCurrent()
            assertEquals(emptyList<RideDocument>(), saved)

            process.die()
            assertTrue(obstacle.deleteRecursively())
            val next = Process(this)

            assertEquals(before + listOf(listOf("$ride-a", "$ride-b", "$ride-c")), next.store.logged())
            next.die()
            advanceTimeBy(20 * 60_000)
        }
    }

    @Test
    fun aRideJudgedShortIsJudgedAgainWithTheNextPart() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        ride(store, "a", 3)
        advanceTimeBy(5 * 60_000)
        ride(store, "b", 3)

        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(RideTrial(listOf("a", "b"), clock() + 15 * 60_000), trial("id0"))
    }
}
