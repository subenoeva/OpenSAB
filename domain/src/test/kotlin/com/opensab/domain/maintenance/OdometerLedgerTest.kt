package com.opensab.domain.maintenance

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideJson
import com.opensab.domain.ride.store.RideRefusal
import com.opensab.domain.ride.store.RideRetention
import com.opensab.domain.ride.store.RideToImport
import com.opensab.domain.ride.store.SegmentDocument
import com.opensab.domain.ride.store.SegmentMileage
import com.opensab.domain.ride.store.SegmentToImport
import com.opensab.domain.ride.store.ShortRidePolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Against the real ride store: what matters is that no edit of the log moves distance. */
@OptIn(ExperimentalCoroutinesApi::class)
class OdometerLedgerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val a = "02:00:00:00:00:0A"
    private val b = "02:00:00:00:00:0B"
    private val origin = LatLon(42.5, -8.8)
    private val hour = 3_600_000L
    private val root get() = folder.root.resolve("rides")
    private var nextId = 0

    private fun TestScope.clock() = T0 + testScheduler.currentTime

    private fun TestScope.store(shortRides: ShortRidePolicy = ShortRidePolicy.KeepAll) =
        FileRideStore(root, backgroundScope, now = { clock() }, shortRides = { shortRides }) { "id${nextId++}" }

    private fun FileRideStore.open(
        segment: String,
        address: String?,
        start: Long,
        hundredsOfMeters: Int,
        merge: Long = 0,
        onTrial: Boolean = false,
    ) {
        submit(RideCommand.Open(segment, 1, address, null, start, merge, onTrial = onTrial))
        val second = (start - T0) / 1_000
        submit(RideCommand.Append(segment, (0..hundredsOfMeters).map { fixAt(second + it * 5, east(origin, it * 100.0), speed = 20.0) }, emptyList()))
    }

    private fun FileRideStore.close(segment: String, end: Long, canBeShort: Boolean = false) =
        submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, null, end, canBeShort))

    private fun FileRideStore.record(
        segment: String,
        address: String?,
        start: Long,
        hundredsOfMeters: Int,
        merge: Long = 0,
        onTrial: Boolean = false,
        canBeShort: Boolean = false,
    ) {
        open(segment, address, start, hundredsOfMeters, merge, onTrial)
        close(segment, start + 60_000, canBeShort)
    }

    private val quarter = 15 * 60_000L
    private val atLeastOneKm = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = quarter)

    /** Records from now with the filter on. Returns where the ride is if it is left on trial. */
    private suspend fun TestScope.filtered(store: FileRideStore, segment: String, hundredsOfMeters: Int, start: Long = clock()): File? {
        store.record(segment, a, start, hundredsOfMeters, merge = quarter, onTrial = true, canBeShort = true)
        store.flush()
        return root.resolve(".trials").listFiles().orEmpty().singleOrNull { it.resolve(segment).isDirectory }
    }

    private fun isWaiting(ride: File?, store: FileRideStore) {
        assertTrue(ride!!.resolve("trial.json").exists())
        assertEquals(emptyList<RideDocument>(), store.rides.value)
    }

    private fun TestScope.letItsTimePass(ride: File) {
        advanceTimeBy(RideJson.decodeTrial(ride.resolve("trial.json").readText()).untilMillis + 1_001 - clock())
        runCurrent()
        assertFalse(ride.exists())
    }

    @Test
    fun aDiscardedRideStillCounts() = runTest {
        val store = store(atLeastOneKm)
        val counters = Counters(store)

        val counted = filtered(store, "a1", 5)
        isWaiting(counted, store)
        counters.expect(500.0, 0.0)
        isWaiting(counted, store)
        letItsTimePass(counted!!)
        counters.expect(500.0, 0.0)

        val pending = filtered(store, "a2", 5)
        isWaiting(pending, store)
        letItsTimePass(pending!!)
        counters.expect(1_000.0, 0.0)
        counters.expect(1_000.0, 0.0)
        assertEquals(emptyList<RideDocument>(), store.rides.value)
    }

    @Test
    fun aRideKeptAfterWaitingCountsOnce() = runTest {
        val store = store(atLeastOneKm)
        val counters = Counters(store)
        val ride = filtered(store, "a1", 6)
        isWaiting(ride, store)
        counters.expect(600.0, 0.0)

        advanceTimeBy(5 * 60_000)
        filtered(store, "a2", 6)

        assertFalse(ride!!.exists())
        assertEquals(listOf("a1", "a2"), store.rides.value.single().segmentIds)
        counters.expect(1_200.0, 0.0)
    }

    @Test
    fun aLateSessionCountsItsOwnDistanceOnce() = runTest {
        val store = store(atLeastOneKm)
        val counters = Counters(store)
        val ride = filtered(store, "a1", 5)
        isWaiting(ride, store)
        letItsTimePass(ride!!)

        filtered(store, "a2", 15, start = clock() - 1_001)

        assertEquals(listOf("a2"), store.rides.value.single().segmentIds)
        counters.expect(2_000.0, 0.0)
        counters.expect(2_000.0, 0.0)
    }

    /** Both counters looking at the log after every step, as the app does. */
    private inner class Counters(private val store: FileRideStore) {
        var ofA = OdometerLedger()
        var ofB = OdometerLedger()

        suspend fun look() {
            store.flush()
            val pending = store.pendingMileage.value
            ofA = ofA.reconcile(a, store.rides.value, pending)
            ofB = ofB.reconcile(b, store.rides.value, pending)
            store.submit(RideCommand.MileageTaken(pending))
            store.flush()
            assertTrue(store.pendingMileage.value.isEmpty())
        }

        suspend fun expect(metersOfA: Double, metersOfB: Double) {
            look()
            assertEquals("bike A", metersOfA, ofA.totalMeters, 1.0)
            assertEquals("bike B", metersOfB, ofB.totalMeters, 1.0)
        }
    }

    private fun FileRideStore.rideOf(segment: String) = rides.value.single { segment in it.segmentIds }

    /** 5 of the 7 km were ridden while paused: the track will measure them, and the reading had them. */
    @Test
    fun aReadingTakenAfterAPauseDoesNotCountThePauseTwice() {
        val live = LiveRide("s", T0, 2_000.0, LiveRideStatus.RECORDING, odometerMeters = 7_000.0)
        val closed = RideDocument("r", vehicleAddress = a, segmentIds = listOf("s"), mileage = listOf(SegmentMileage("s", a, 7_500.0, T0 + hour)))

        val ledger = OdometerLedger.from(T0 + 60_000, live).reconcile(a, listOf(closed))

        assertEquals(500.0, ledger.totalMeters, 0.0)
    }

    @Test
    fun joiningTheRidesOfTwoBikesMovesNoDistanceBetweenThem() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("b1", b, T0, 20)
        store.record("a1", a, T0 + hour, 10)
        counters.expect(1_000.0, 2_000.0)

        store.submit(RideCommand.JoinWithPrevious(store.rideOf("a1").id))
        counters.expect(1_000.0, 2_000.0)
        assertEquals(listOf("b1", "a1"), store.rides.value.single().segmentIds)
        // Nor for a counter that had never looked before.
        assertEquals(1_000.0, OdometerLedger().reconcile(a, store.rides.value).totalMeters, 1.0)
        assertEquals(2_000.0, OdometerLedger().reconcile(b, store.rides.value).totalMeters, 1.0)

        store.submit(RideCommand.SplitSegment(store.rides.value.single().id, "a1"))
        counters.expect(1_000.0, 2_000.0)
        assertEquals(1_000.0, OdometerLedger().reconcile(a, store.rides.value).totalMeters, 1.0)

        store.submit(RideCommand.DeleteAll)
        counters.expect(1_000.0, 2_000.0)
    }

    @Test
    fun deletingAMixedRideTakesNothingFromEitherBike() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("b1", b, T0, 20)
        store.record("a1", a, T0 + hour, 10)
        counters.look()
        store.submit(RideCommand.JoinWithPrevious(store.rideOf("a1").id))
        store.submit(RideCommand.Delete(store.rideOf("b1").id))
        counters.expect(1_000.0, 2_000.0)
    }

    @Test
    fun aMixedRideThatGoesOnGrowsOnlyForTheBikeBeingRidden() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("b1", b, T0, 20)
        store.record("a1", a, T0 + hour, 10)
        store.flush()
        store.submit(RideCommand.JoinWithPrevious(store.rideOf("a1").id))
        store.record("b2", b, T0 + hour + 120_000, 5, merge = 15 * 60_000)
        counters.expect(1_000.0, 2_500.0)
    }

    @Test
    fun joiningWhileRecordingCreditsTheBikeThatRecords() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("b1", b, T0, 20)
        store.record("a1", a, T0 + hour, 10)
        store.open("a2", a, T0 + hour + 120_000, 7, merge = 15 * 60_000)
        store.flush()
        store.submit(RideCommand.JoinWithPrevious(store.rideOf("a1").id))
        store.close("a2", T0 + 2 * hour)
        counters.expect(1_700.0, 2_000.0)
    }

    @Test
    fun deletingWhileRecordingKeepsWhatIsRiddenAfterwards() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("a1", a, T0, 10)
        store.open("a2", a, T0 + 120_000, 7, merge = 15 * 60_000)
        counters.look()
        store.submit(RideCommand.Delete(store.rideOf("a1").id))
        counters.expect(1_000.0, 0.0)
        store.close("a2", T0 + hour)
        counters.expect(1_700.0, 0.0)
    }

    @Test
    fun aMixedRideCutByTheDeathOfTheProcessStillKnowsItsBikes() = runTest {
        val first = store()
        first.record("b1", b, T0, 20)
        first.record("a1", a, T0 + hour, 10)
        first.open("a2", a, T0 + hour + 120_000, 7, merge = 15 * 60_000)
        first.flush()
        first.submit(RideCommand.JoinWithPrevious(first.rideOf("a1").id))
        first.flush()

        Counters(store()).expect(1_700.0, 2_000.0)
    }

    @Test
    fun aRideDeletedBeforeTheCounterLooksStillCounts() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("a1", a, T0, 10)
        store.record("b1", b, T0 + hour, 20)
        counters.look()
        store.record("a2", a, T0 + 2 * hour, 7)
        store.submit(RideCommand.DeleteAll)
        counters.expect(1_700.0, 2_000.0)
    }

    @Test
    fun whateverIsDoneToTheLogAndEvenIfTheProcessDiesTheDistanceWaitsToBeCounted() = runTest {
        val edits = mapOf<String, (FileRideStore) -> List<RideCommand>>(
            "delete" to { s -> listOf(RideCommand.Delete(s.rideOf("a1").id)) },
            "delete all" to { listOf(RideCommand.DeleteAll) },
            "expire" to { listOf(RideCommand.ApplyRetention(RideRetention.ONE_YEAR, T0 + 400 * 24 * hour)) },
            "join and delete" to { s -> listOf(RideCommand.JoinWithPrevious(s.rideOf("a1").id), RideCommand.DeleteAll) },
            "split and delete" to { s -> listOf(RideCommand.SplitSegment(s.rideOf("a1").id, "a2"), RideCommand.DeleteAll) },
        )
        for ((name, edit) in edits) {
            root.deleteRecursively()
            val first = store()
            first.record("b1", b, T0, 20)
            first.record("a1", a, T0 + hour, 10)
            first.record("a2", a, T0 + hour + 120_000, 7, merge = 15 * 60_000)
            first.flush()
            edit(first).forEach(first::submit)
            first.flush()

            // Nobody looked before that process died; the next one looks twice.
            val counters = Counters(store())
            counters.look()
            counters.look()
            assertEquals(name, 1_700.0, counters.ofA.totalMeters, 1.0)
            assertEquals(name, 2_000.0, counters.ofB.totalMeters, 1.0)
            assertTrue(name, store().apply { flush() }.pendingMileage.value.isEmpty())
        }
    }

    @Test
    fun aRideClosedAndDeletedInAHurryAfterADeathIsMeasuredFirst() = runTest {
        val first = store()
        first.open("a1", a, T0, 10)
        first.flush()
        // Dies recording. The next process is told to delete everything before it has read a thing.
        val again = store()
        again.submit(RideCommand.DeleteAll)
        Counters(again).expect(1_000.0, 0.0)
    }

    @Test
    fun aLineCutByTheDeathOfTheProcessSpoilsOnlyItself() = runTest {
        val first = store()
        first.record("a1", a, T0, 10)
        first.flush()
        root.resolve("mileage.ndjson").appendText("\n{\"segmentId\":\"to")
        val again = store()
        again.record("a2", a, T0 + hour, 7)
        again.submit(RideCommand.DeleteAll)
        again.flush()
        Counters(store()).expect(1_700.0, 0.0)
    }

    @Test
    fun aRideWhoseCloseCouldNotBeWrittenIsMeasuredBeforeItIsDeleted() = runTest {
        val store = store()
        store.open("a1", a, T0, 10)
        store.flush()
        val inTheWay = root.resolve("mileage.ndjson").apply { mkdirs() }
        store.close("a1", T0 + hour)
        store.flush()
        assertTrue(store.pendingMileage.value.isEmpty())
        inTheWay.delete()
        val ride = root.list().orEmpty().single()
        store.submit(RideCommand.Delete(ride))
        Counters(store).expect(1_000.0, 0.0)
    }

    @Test
    fun aSegmentListedTwiceAfterACutStaysWhereItsTrackIs() = runTest {
        val first = store()
        first.record("b1", b, T0, 20)
        first.record("a1", a, T0 + hour, 10)
        first.flush()
        val target = first.rideOf("b1")
        val file = root.resolve(target.id).resolve("ride.json")
        file.writeText(RideJson.encodeRide(target.copy(segmentIds = listOf("b1", "a1"), mileage = target.mileage + first.rideOf("a1").mileage)))

        val again = store()
        again.flush()
        assertEquals(listOf(listOf("a1"), listOf("b1")), again.rides.value.map { it.segmentIds })
        assertEquals(target.summary, again.rideOf("b1").summary)
        Counters(again).expect(1_000.0, 2_000.0)
    }

    /** A folder where the temporary file goes makes the write fail, as a full disk or a dying process would. */
    private fun blockWritesOf(rideId: String) = root.resolve(rideId).resolve("ride.json.tmp/x").apply { mkdirs() }.parentFile

    @Test
    fun aJoinCutHalfWayLosesNoSegment() = runTest {
        val first = store()
        first.record("b1", b, T0, 20)
        first.record("a1", a, T0 + hour, 10)
        first.flush()
        val blocked = blockWritesOf(first.rideOf("b1").id)
        first.submit(RideCommand.JoinWithPrevious(first.rideOf("a1").id))
        first.flush()
        blocked.deleteRecursively()

        val again = store()
        again.flush()
        assertEquals(setOf("a1", "b1"), again.rides.value.flatMap { it.segmentIds }.toSet())
        Counters(again).expect(1_000.0, 2_000.0)
    }

    @Test
    fun aSplitCutHalfWayLosesNoSegment() = runTest {
        val first = store()
        first.record("a1", a, T0, 10)
        first.record("a2", a, T0 + 120_000, 7, merge = 15 * 60_000)
        first.flush()
        val blocked = blockWritesOf("id$nextId")
        first.submit(RideCommand.SplitSegment(first.rides.value.single().id, "a2"))
        first.flush()
        blocked.deleteRecursively()

        val again = store()
        again.flush()
        assertEquals(setOf("a1", "a2"), again.rides.value.flatMap { it.segmentIds }.toSet())
        Counters(again).expect(1_700.0, 0.0)
    }

    /** A folder in its place, with something in it, makes every write of the distances fail. */
    private fun blockTheDistances() = root.resolve("mileage.ndjson/x").apply { mkdirs() }.parentFile

    /** Every segment with a track, by ride folder. */
    private fun tracks() = root.walk().filter { it.name == "track.bin" }.map { it.parentFile.parentFile.name to it.parentFile.name }.toSet()

    @Test
    fun aRideWhoseDistanceCannotBeWrittenIsNotTouchedAndTheRiderIsTold() = runTest {
        val tenYears = RideCommand.ApplyRetention(RideRetention.ONE_YEAR, T0 + 3_650 * 24 * hour)
        val edits = mapOf(
            "delete" to (listOf(RideCommand.Delete("id1")) to RideRefusal.DELETE),
            "delete several" to (listOf(RideCommand.Delete("id0"), RideCommand.Delete("id1")) to RideRefusal.DELETE),
            "delete all" to (listOf(RideCommand.DeleteAll) to RideRefusal.DELETE),
            "expire" to (listOf(tenYears) to RideRefusal.DELETE),
            "join" to (listOf(RideCommand.JoinWithPrevious("id1")) to RideRefusal.REARRANGE),
            "split" to (listOf(RideCommand.SplitSegment("id1", "a2")) to RideRefusal.REARRANGE),
        )
        for ((name, edit) in edits) {
            val (commands, refusal) = edit
            root.deleteRecursively()
            nextId = 0
            val store = store()
            val blocked = blockTheDistances()
            store.record("b1", b, T0, 20)
            store.record("a1", a, T0 + hour, 10)
            store.record("a2", a, T0 + hour + 120_000, 7, merge = 15 * 60_000)
            store.flush()
            val before = tracks()
            assertEquals(name, setOf("id0" to "b1", "id1" to "a1", "id1" to "a2"), before)

            commands.forEach(store::submit)
            store.flush()
            assertEquals(name, before, tracks())
            assertEquals("$name leaves both in the log", setOf("id0", "id1"), store.rides.value.map { it.id }.toSet())
            assertEquals(name, setOf(refusal), store.refused.value)
            store.refusalsShown(setOf(refusal))
            assertTrue(name, store.refused.value.isEmpty())

            // With room again the same edit goes through and nothing ridden is missing.
            blocked.deleteRecursively()
            commands.forEach(store::submit)
            store.submit(RideCommand.DeleteAll)
            store.flush()
            assertTrue(name, tracks().isEmpty())
            assertTrue(name, store.refused.value.isEmpty())
            Counters(store()).apply { look() }.let {
                assertEquals(name, 1_700.0, it.ofA.totalMeters, 1.0)
                assertEquals(name, 2_000.0, it.ofB.totalMeters, 1.0)
            }
        }
    }

    @Test
    fun oneRideThatCannotGoDoesNotKeepTheOthers() = runTest {
        val store = store()
        store.record("b1", b, T0, 20)
        store.flush()
        val written = root.resolve("mileage.ndjson").readBytes()
        root.resolve("mileage.ndjson").delete()
        val blocked = blockTheDistances()
        store.record("a1", a, T0 + hour, 10)
        store.record("b2", b, T0 + 2 * hour, 5)
        store.submit(RideCommand.DeleteAll)
        store.flush()
        assertEquals(setOf("a1", "b2"), tracks().map { it.second }.toSet())
        blocked.deleteRecursively()
        root.resolve("mileage.ndjson").writeBytes(written)
        store.submit(RideCommand.DeleteAll)
        Counters(store).expect(1_000.0, 2_500.0)
    }

    @Test
    fun aRefusedDeletionLeavesTheRecordingWhereItWas() = runTest {
        val store = store()
        val blocked = blockTheDistances()
        store.record("a1", a, T0, 10)
        store.open("a2", a, T0 + 120_000, 7, merge = 15 * 60_000)
        store.submit(RideCommand.Delete("id0"))
        store.flush()
        assertEquals(setOf("id0" to "a1", "id0" to "a2"), tracks())
        blocked.deleteRecursively()
        store.close("a2", T0 + hour)
        Counters(store).expect(1_700.0, 0.0)
    }

    @Test
    fun aSegmentWhoseCloseWasNeverWrittenIsMeasuredFromItsTrackBeforeItGoes() = runTest {
        val store = store()
        store.open("a1", a, T0, 10)
        store.flush()
        val blocked = root.resolve("id0/a1/segment.json.tmp/x").apply { mkdirs() }.parentFile
        store.close("a1", T0 + hour)
        store.flush()
        blocked.deleteRecursively()
        assertFalse(root.resolve("id0/a1/segment.json").exists())
        store.submit(RideCommand.Delete("id0"))
        store.flush()
        assertTrue(tracks().isEmpty())
        Counters(store).expect(1_000.0, 0.0)
    }

    @Test
    fun distancesThatCouldNotBeReadAreNotThrownAwayWithTheCountedOnes() = runTest {
        val first = store()
        first.record("a1", a, T0, 10)
        first.submit(RideCommand.DeleteAll)
        first.flush()
        val file = root.resolve("mileage.ndjson")
        val written = file.readBytes()
        file.delete()
        val blocked = blockTheDistances()
        val again = store()
        again.flush()
        blocked.deleteRecursively()
        file.writeBytes(written)

        again.record("a2", a, T0 + hour, 7)
        again.flush()
        val counters = Counters(again)
        val pending = again.pendingMileage.value
        counters.ofA = counters.ofA.reconcile(a, again.rides.value, pending)
        again.submit(RideCommand.MileageTaken(pending))
        again.flush()
        counters.expect(1_700.0, 0.0)
    }

    @Test
    fun aJoinThatStopsHalfWayIsToldAndCanBeRepeated() = runTest {
        val store = store()
        store.record("b1", b, T0, 20)
        store.record("a1", a, T0 + hour, 10)
        store.record("a2", a, T0 + hour + 120_000, 7, merge = 15 * 60_000)
        store.flush()
        val inTheWay = root.resolve("id0/a2/x").apply { mkdirs() }.parentFile
        store.submit(RideCommand.JoinWithPrevious("id1"))
        store.flush()
        assertEquals(setOf(RideRefusal.REARRANGE), store.refused.value)
        assertEquals(setOf("b1", "a1", "a2"), tracks().map { it.second }.toSet())
        inTheWay.deleteRecursively()

        store.submit(RideCommand.JoinWithPrevious("id1"))
        store.flush()
        assertEquals(setOf("id0" to "b1", "id0" to "a1", "id0" to "a2"), tracks())
        assertEquals(listOf("b1", "a1", "a2"), store.rides.value.single().segmentIds)
        Counters(store).expect(1_700.0, 2_000.0)
    }

    @Test
    fun aSplitOrADeletionThatCannotMoveTheSegmentLeavesNoEmptyRide() = runTest {
        val store = store()
        store.record("a1", a, T0, 10)
        store.open("a2", a, T0 + 120_000, 7, merge = 15 * 60_000)
        store.flush()
        for (command in listOf(RideCommand.SplitSegment("id0", "a2"), RideCommand.Delete("id0"))) {
            root.resolve("id$nextId/a2/x").mkdirs()
            store.submit(command)
            store.flush()
            assertEquals(listOf("id0"), store.rides.value.map { it.id })
            assertEquals(setOf("id0" to "a1", "id0" to "a2"), tracks())
        }
        store.close("a2", T0 + hour)
        Counters(store).expect(1_700.0, 0.0)
    }

    /** An old ride of B and one of A from two days before [expireAYear], both closed. */
    private suspend fun FileRideStore.oldAndRecent() {
        record("b1", b, T0, 20)
        record("a1", a, T0 + 398 * 24 * hour, 10)
        flush()
    }

    private val expireAYear = RideCommand.ApplyRetention(RideRetention.ONE_YEAR, T0 + 400 * 24 * hour)

    private fun rideFile(id: String) = root.resolve(id).resolve("ride.json")

    @Test
    fun aJoinCutBeforeItsSummaryIsFinishedAtTheStartAndDoesNotExpire() = runTest {
        val first = store()
        first.oldAndRecent()
        val old = first.rideOf("b1")
        val recent = first.rideOf("a1")
        // As it is left once the last track has moved: both listed, the summary still that of the old ride.
        rideFile("id0").writeText(RideJson.encodeRide(old.copy(segmentIds = listOf("b1", "a1"), mileage = old.mileage + recent.mileage)))
        root.resolve("id1/a1").renameTo(root.resolve("id0/a1"))

        val again = store()
        again.flush()
        assertEquals(recent.summary!!.endMillis, again.rideOf("a1").summary!!.endMillis)
        again.submit(expireAYear)
        again.flush()
        assertEquals(setOf("id0" to "b1", "id0" to "a1"), tracks())
        Counters(again).expect(1_000.0, 2_000.0)
    }

    @Test
    fun aSplitCutBeforeItsSummariesIsFinishedAtTheStart() = runTest {
        val first = store()
        first.oldAndRecent()
        val old = first.rideOf("b1").summary!!
        first.submit(RideCommand.JoinWithPrevious("id1"))
        first.flush()
        val joined = first.rides.value.single()
        // The recent segment is already out, in a ride of its own not summarised yet.
        rideFile("id9").apply { parentFile.mkdirs() }
            .writeText(RideJson.encodeRide(RideDocument("id9", segmentIds = listOf("a1"), mileage = joined.mileage.filter { it.segmentId == "a1" })))
        root.resolve("id0/a1").renameTo(root.resolve("id9/a1"))
        rideFile("id0").writeText(RideJson.encodeRide(joined.copy(segmentIds = listOf("b1"))))

        val again = store()
        again.flush()
        assertEquals(old, again.rideOf("b1").summary)
        again.submit(expireAYear)
        again.flush()
        assertEquals(setOf("id9" to "a1"), tracks())
    }

    @Test
    fun aRideDoesNotExpireByASummaryItsTracksDeny() = runTest {
        val store = store()
        store.oldAndRecent()
        val recent = store.rideOf("a1")
        // Behind the store's back, so nothing at the start can have mended it.
        rideFile("id1").writeText(RideJson.encodeRide(recent.copy(summary = store.rideOf("b1").summary)))
        store.submit(RideCommand.SetNotes("id1", "Coast"))
        store.submit(expireAYear)
        store.flush()
        assertEquals(setOf("id1" to "a1"), tracks())
        assertEquals("and the summary is put right", recent.summary, store.rideOf("a1").summary)
    }

    @Test
    fun ridesExpiringOrWithoutABikeChangeNothing() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("a1", a, T0, 10)
        store.record("n1", null, T0 + hour, 10)
        counters.expect(1_000.0, 0.0)
        store.submit(RideCommand.ApplyRetention(RideRetention.ONE_YEAR, T0 + 400 * 24 * hour))
        store.flush()
        assertTrue(store.rides.value.isEmpty())
        counters.expect(1_000.0, 0.0)
    }

    @Test
    fun aRideFromAnOlderVersionIsMeasuredAndKeepsWhatTheRiderWrote() = runTest {
        val first = store()
        first.record("a1", a, T0, 10)
        first.flush()
        val id = first.rides.value.single().id
        first.submit(RideCommand.Rename(id, "Coast"))
        first.flush()
        val file = root.resolve(id).resolve("ride.json")
        val before = RideJson.decodeRide(file.readText())
        file.writeText(RideJson.encodeRide(before.copy(mileage = emptyList())))

        val again = store()
        again.flush()
        assertEquals(before, again.rides.value.single())
        assertEquals(1_000.0, before.mileage.single().meters, 1.0)
    }

    /** One kilometre per segment. The file claims its motorcycles, distances and an [end] after any count started. */
    private fun imported(id: String, vararg owners: Pair<String, String?>, start: Long = T0, end: Long = start): RideToImport {
        val segments = owners.mapIndexed { n, (segment, _) ->
            val from = start + n * hour
            val fixes = (0..10).map { fixAt((from - T0) / 1_000 + it * 5, east(origin, it * 100.0), speed = 20.0) }
            SegmentToImport(SegmentDocument(segment, startMillis = from, endMillis = from + 60_000, closeKind = CloseKind.SESSION_CLOSED), fixes, emptyList())
        }
        val mileage = owners.map { (segment, owner) -> SegmentMileage(segment, owner, meters = 9e9, endMillis = end) }
        return RideToImport(RideDocument(id, vehicleAddress = owners.first().second, segmentIds = owners.map { it.first }, mileage = mileage), segments)
    }

    private suspend fun FileRideStore.import(vararg rides: RideToImport) {
        val staged = stage(rides.asSequence())
        commit(staged)
        discard(staged)
        flush()
    }

    @Test
    fun aRideFromOutsideNeverCountsWhateverIsDoneToIt() = runTest {
        val edits = mapOf<String, (FileRideStore) -> List<RideCommand>>(
            "nothing" to { emptyList() },
            "delete" to { listOf(RideCommand.Delete("r")) },
            "delete all" to { listOf(RideCommand.DeleteAll) },
            "expire" to { listOf(RideCommand.ApplyRetention(RideRetention.ONE_YEAR, T0 + 4_000 * 24 * hour)) },
            "split" to { listOf(RideCommand.SplitSegment("r", "s2")) },
            "split and delete" to { listOf(RideCommand.SplitSegment("r", "s2"), RideCommand.DeleteAll) },
            "join to a recorded one" to { listOf(RideCommand.JoinWithPrevious("r")) },
            "join, split and delete" to { s -> listOf(RideCommand.JoinWithPrevious("r"), RideCommand.SplitSegment(s.rideOf("a1").id, "s1"), RideCommand.DeleteAll) },
            "join a recorded one to it" to { s -> listOf(RideCommand.JoinWithPrevious(s.rideOf("a9").id)) },
        )
        for ((name, edit) in edits) {
            for (looksBefore in listOf(true, false)) {
                root.deleteRecursively()
                val first = store()
                first.record("a1", a, T0, 10)
                first.record("a9", a, T0 + 9 * hour, 5)
                first.import(imported("r", "s1" to a, "s2" to b, start = T0 + hour, end = T0 + 5_000 * 24 * hour))
                val counters = Counters(first)
                if (looksBefore) counters.expect(1_500.0, 0.0)
                edit(first).forEach(first::submit)
                first.flush()
                if (looksBefore) counters.expect(1_500.0, 0.0)
                // And a counter that only starts to look at the next start.
                Counters(store()).apply { look() }.let {
                    if (!looksBefore) assertEquals(name, 1_500.0, it.ofA.totalMeters, 1.0)
                    assertEquals(name, 0.0, it.ofB.totalMeters, 0.0)
                }
            }
        }
    }

    @Test
    fun ridingOnInAnImportedRideCountsOnlyWhatIsRidden() = runTest {
        val store = store()
        store.import(imported("r", "s1" to a))
        store.record("a2", a, T0 + 120_000, 7, merge = 15 * 60_000)
        store.flush()
        assertEquals(listOf("s1", "a2"), store.rides.value.single().segmentIds)
        Counters(store).expect(700.0, 0.0)
    }

    /** The recording was counted when it was ridden: getting it back adds nothing and takes nothing away. */
    @Test
    fun aRideDeletedAndRestoredStaysCountedOnce() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("a1", a, T0, 10)
        counters.expect(1_000.0, 0.0)
        store.submit(RideCommand.DeleteAll)
        store.import(imported("back", "a1" to a))
        assertEquals(listOf("back"), store.rides.value.map { it.id })
        counters.expect(1_000.0, 0.0)
        Counters(store()).expect(0.0, 0.0)
    }

    @Test
    fun anImportFinishedAtTheStartCountsNothingEither() = runTest {
        val staged = store().stage(sequenceOf(imported("r", "s1" to a), imported("kept", "s2" to a, start = T0 + 9 * hour)))
        root.resolve(staged.folder).resolve(FileRideStore.COMMITTED).writeText("")
        val next = store()
        next.submit(RideCommand.Delete("r"))
        next.flush()
        assertEquals(listOf("kept"), next.rides.value.map { it.id })
        Counters(next).expect(0.0, 0.0)
    }

    private fun ride(segment: String, meters: Double, end: Long?, address: String = a, owner: String = address) =
        RideDocument("r$segment", vehicleAddress = address, segmentIds = listOf(segment), mileage = listOf(SegmentMileage(segment, owner, meters, end)))

    @Test
    fun aRideImportedFromBeforeTheCountIsNotRiddenAgain() {
        val ledger = OdometerLedger(sinceMillis = 1_000)
        assertEquals(0.0, ledger.reconcile(a, listOf(ride("old", 50.0, 999))).totalMeters, 0.0)
        assertEquals(50.0, ledger.reconcile(a, listOf(ride("new", 50.0, 1_000))).totalMeters, 0.0)
    }

    @Test
    fun aRideShownUnderAnotherBikeStaysWithTheOneThatRecordedIt() {
        val moved = listOf(ride("x", 50.0, 1, address = b, owner = a))
        assertEquals(50.0, OdometerLedger().reconcile(a, moved).totalMeters, 0.0)
        assertEquals(0.0, OdometerLedger().reconcile(b, moved).totalMeters, 0.0)
    }

    @Test
    fun whatWasCreditedIsNeverTakenBackOrRepeated() {
        val once = OdometerLedger().reconcile(a.lowercase(), listOf(ride("x", 50.0, 1)))
        assertEquals(once, once.reconcile(a, listOf(ride("x", 50.0, 1))))
        assertEquals(once, once.reconcile(a, listOf(ride("x", 20.0, 1))))
        assertEquals(once, once.reconcile(a, emptyList()))
    }
}
