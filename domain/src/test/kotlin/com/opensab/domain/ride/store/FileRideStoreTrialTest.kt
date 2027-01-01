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
import org.junit.Assert.assertNotNull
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

    // ---- Waiting for the next session ---------------------------------------------------------

    /** Lets the virtual time get to [instant], whatever the phone's clock says, and runs what is due. */
    private fun TestScope.advanceTo(instant: Long) {
        advanceTimeBy(instant - T0 - testScheduler.currentTime)
        runCurrent()
    }

    /** A ride left on trial. Returns the last instant a session can join it. */
    private suspend fun TestScope.waitingRide(store: FileRideStore, id: String = "a", hundreds: Int = 5, vehicle: String = "F8:55"): Long {
        ride(store, id, hundreds, vehicle = vehicle)
        return trial(holder(id)!!)!!.untilMillis
    }

    /** The ride on trial that has [segment], or null when none has. */
    private fun holder(segment: String): String? = onTrial().singleOrNull { trials.resolve(it).resolve(segment).isDirectory }

    private val after500m get() = east(origin, 500.0)

    @Test
    fun aShortRideGoesWhenNobodyContinuesIt() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)

        advanceTo(until)
        assertEquals("id0", holder("a"))
        advanceTo(until + 1_000)
        assertEquals("id0", holder("a"))
        advanceTo(until + 1_001)

        assertEquals(emptyList<String>(), onTrial())
        assertEquals(emptyList<List<String>>(), store.logged())
    }

    @Test
    fun offSavedDuringTheWindowKeepsTheRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val saved = listen(store)
        val until = waitingRide(store)
        policy = ShortRidePolicy.KeepAll

        advanceTo(until + 1_001)

        assertEquals(listOf(listOf("a")), store.logged())
        runCurrent()
        assertEquals("nobody is told hours later", emptyList<RideDocument>(), saved)
    }

    @Test
    fun aReviewShowsAtOnceWhatTheFilterNoLongerWants() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        waitingRide(store)
        advanceTimeBy(2 * 60_000)
        open(store, "b", window = 0)
        append(store, "b", 2)
        store.flush()
        assertEquals(listOf("id0", "id1"), onTrial())

        policy = ShortRidePolicy.KeepAll
        store.submit(RideCommand.ReviewTrials)
        assertEquals(listOf(listOf("a")), store.logged())
        assertEquals("still recording", "id1", holder("b"))

        advanceTimeBy(60_000)
        close(store, "b")
        assertEquals(listOf(listOf("a"), listOf("b")), store.logged())
    }

    @Test
    fun anUnsettledRestoreOnlyDelaysTheDiscard() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        policy = ShortRidePolicy.Unsettled
        advanceTo(until + 1_001)
        store.submit(RideCommand.ReviewTrials)
        store.flush()
        assertEquals("id0", holder("a"))

        policy = atLeastOneKm
        store.submit(RideCommand.ReviewTrials)

        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun aLowerMinimumSavesARideThatWaits() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store, hundreds = 8)
        policy = ShortRidePolicy.AtLeast(500.0, 15 * 60_000)

        advanceTo(until + 1_001)

        assertEquals(listOf(listOf("a")), store.logged())
    }

    @Test
    fun aRideDamagedWhileItWaitsIsKept() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        assertTrue(trials.resolve("id0/a/track.bin").delete())

        advanceTo(until + 1_001)

        assertEquals(listOf(listOf("a")), store.logged())
    }

    /** One opens late enough to be undecided when the time is over, and the other has joined by then. */
    @Test
    fun aSessionJoinedByTimeThatEndsEmptyLeavesTheRideToItsDeadline() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        for (minutesBefore in listOf(1, 3)) {
            val until = waitingRide(store, "a$minutesBefore")
            advanceTo(until - minutesBefore * 60_000)
            open(store, "b$minutesBefore")
            advanceTo(until + 1_001)
            assertNotNull("somebody may still continue it", holder("a$minutesBefore"))
            advanceTo(until + 3 * 60_000)
            assertEquals("it joined by time", holder("a$minutesBefore")!!, holder("b$minutesBefore"))

            close(store, "b$minutesBefore")

            assertEquals(emptyList<List<String>>(), store.logged())
            assertEquals(emptyList<String>(), onTrial())
        }
    }

    @Test
    fun aSessionJoinedByTimeThatGetsFixesCounts() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        for (minutesBefore in listOf(1, 3)) {
            val before = store.logged()
            val until = waitingRide(store, "a$minutesBefore")
            advanceTo(until - minutesBefore * 60_000)
            open(store, "b$minutesBefore")
            advanceTo(until + 3 * 60_000)
            append(store, "b$minutesBefore", 9, from = after500m)
            advanceTimeBy(60_000)
            close(store, "b$minutesBefore")

            assertEquals(before + listOf(listOf("a$minutesBefore", "b$minutesBefore")), store.logged())
            advanceTimeBy(20 * 60_000)
        }
    }

    @Test
    fun anEmptySessionEndedByTheRiderKeepsTheRideItJoined() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        waitingRide(store)
        advanceTimeBy(60_000)
        open(store, "b")
        advanceTimeBy(121_000)
        store.flush()
        assertEquals("id0", holder("b"))

        close(store, "b", canBeShort = false, kind = CloseKind.RIDER_ENDED)

        assertEquals(listOf(listOf("a")), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun aWiderWindowDoesNotReviveARideThatIsOver() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        advanceTo(until - 60_000)
        // The timer is late: on the phone's clock it is six minutes later already.
        skewMillis = 6 * 60_000
        open(store, "b", window = 60 * 60_000)
        append(store, "b", 15, from = after500m)
        store.flush()
        assertEquals(listOf("id0", "id1"), onTrial())

        advanceTo(until + 1_001)
        close(store, "b")

        assertEquals(listOf(listOf("b")), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun aSessionConnectedInTimeWithALateFixJoins() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        advanceTo(until - 60_000)
        open(store, "b")
        advanceTimeBy(90_000)
        append(store, "b", 6, from = after500m)
        advanceTimeBy(60_000)
        close(store, "b")

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }

    @Test
    fun aSessionAtTheLastInstantJoins() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        advanceTo(until)
        open(store, "b")
        advanceTo(until + 1_001)
        append(store, "b", 6, from = after500m)
        advanceTimeBy(60_000)
        close(store, "b")

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }

    @Test
    fun anEarlyDeadlineWaitsForASessionAtTheLastInstant() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        for (early in listOf(1L, 1_001L)) {
            val before = store.logged()
            skewMillis = 0
            val until = waitingRide(store, "a$early")
            skewMillis = -early
            advanceTo(until + 1_001)
            assertNotNull("its time is not over on the phone's clock", holder("a$early"))

            open(store, "b$early", start = until)
            append(store, "b$early", 6, from = after500m)
            advanceTimeBy(60_000)
            close(store, "b$early")

            assertEquals(before + listOf(listOf("a$early", "b$early")), store.logged())
            advanceTimeBy(20 * 60_000)
        }
    }

    @Test
    fun aSessionOneMillisecondLateIsAnotherRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store

        val first = waitingRide(store, "a1")
        advanceTo(first + 1)
        open(store, "b1")
        advanceTo(first + 1_001)
        assertNotNull("nobody knows yet where the new one goes", holder("a1"))
        append(store, "b1", 15, from = after500m)
        store.flush()
        assertNull(holder("a1"))
        advanceTimeBy(60_000)
        close(store, "b1")
        assertEquals(listOf(listOf("b1")), store.logged())
        advanceTimeBy(20 * 60_000)

        val second = waitingRide(store, "a2")
        advanceTo(second + 1_001)
        assertNull(holder("a2"))
        open(store, "b2", start = second + 1)
        append(store, "b2", 15, from = after500m)
        advanceTimeBy(60_000)
        close(store, "b2")
        assertEquals(listOf(listOf("b1"), listOf("b2")), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun aSessionHeldUpPastTheRoomStartsItsOwnRide() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        advanceTo(until + 1_001)
        open(store, "b", start = until)
        append(store, "b", 15, from = after500m)
        advanceTimeBy(60_000)
        close(store, "b")

        assertEquals(listOf(listOf("b")), store.logged())
        assertEquals(16, store.fixes(store.rides.value.single().id))
        assertEquals(emptySet<RideRefusal>(), store.refused.value)
    }

    @Test
    fun aSessionAlreadyQueuedIsWaitedFor() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store)
        // Up to the instant the time is over, without what is due in it: the session gets there first.
        advanceTimeBy(until + 1_001 - T0 - testScheduler.currentTime)
        open(store, "b", start = until)
        runCurrent()
        assertEquals("id0", holder("a"))
        append(store, "b", 6, from = after500m)
        advanceTimeBy(60_000)
        close(store, "b")

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }

    @Test
    fun aSessionFarAwayDoesNotJoin() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val until = waitingRide(store, "a1")
        advanceTimeBy(60_000)
        ride(store, "far", 20, from = east(origin, 5_000.0))
        assertNotNull(holder("a1"))
        advanceTo(until + 1_001)
        assertEquals(listOf(listOf("far")), store.logged())
        assertEquals(emptyList<String>(), onTrial())

        advanceTimeBy(20 * 60_000)
        val next = waitingRide(store, "a2")
        advanceTimeBy(60_000)
        ride(store, "other", 20, from = after500m, vehicle = "02:00")
        assertNotNull(holder("a2"))
        advanceTo(next + 1_001)
        assertEquals(listOf(listOf("far"), listOf("other")), store.logged())
        assertEquals(emptyList<String>(), onTrial())
    }

    @Test
    fun anOldDeadlineDoesNotTouchARideThatWentOn() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val first = waitingRide(store, hundreds = 3)
        advanceTimeBy(5 * 60_000)
        val second = waitingRide(store, "b", hundreds = 3)

        advanceTo(first + 1_001)
        assertEquals(RideTrial(listOf("a", "b"), second), trial("id0"))
        advanceTo(second + 1_001)

        assertEquals(emptyList<String>(), onTrial())
        assertEquals(emptyList<List<String>>(), store.logged())
    }

    @Test
    fun aClockSetBackOnlyDelaysTheDiscard() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        waitingRide(store)
        advanceTimeBy(7 * 60_000)
        skewMillis = -2 * 60 * 60_000L
        advanceTimeBy(60 * 60_000)
        runCurrent()
        assertEquals("id0", holder("a"))

        skewMillis = 0
        advanceTimeBy(61 * 60_000)
        runCurrent()

        assertEquals(emptyList<String>(), onTrial())
        assertEquals(emptyList<List<String>>(), store.logged())
    }

    @Test
    fun twoShortRidesOfTwoBikesAreBothDiscarded() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        waitingRide(store, "a")
        advanceTimeBy(3 * 60_000)
        val until = waitingRide(store, "b", vehicle = "02:00")
        assertEquals(2, onTrial().size)

        advanceTo(until + 1_001)

        assertEquals(emptyList<String>(), onTrial())
        assertEquals(emptyList<List<String>>(), store.logged())
        assertEquals(listOf("02:00", "F8:55"), store.pendingMileage.value.map { it.vehicleAddress!! }.sorted())
    }

    @Test
    fun aKeptRideThatCouldNotBeMovedShowsAsSoonAsItCan() = runTest {
        policy = atLeastOneKm
        val store = Process(this).store
        val obstacle = block()
        ride(store, "a", 3, canBeShort = false)
        advanceTimeBy(5 * 60_000)
        ride(store, "b", 3)
        advanceTimeBy(2 * 60 * 60_000)
        runCurrent()
        isHiddenAndKept("id0", "a", "b")

        assertTrue(obstacle.deleteRecursively())
        store.submit(RideCommand.ReviewTrials)

        assertEquals(listOf(listOf("a", "b")), store.logged())
    }
}
