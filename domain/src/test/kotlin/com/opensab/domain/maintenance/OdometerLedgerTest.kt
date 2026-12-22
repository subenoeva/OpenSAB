package com.opensab.domain.maintenance

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideJson
import com.opensab.domain.ride.store.SegmentMileage
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Against the real ride store: what matters is that no edit of the log moves distance. */
class OdometerLedgerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val a = "02:00:00:00:00:0A"
    private val b = "02:00:00:00:00:0B"
    private val origin = LatLon(42.5, -8.8)
    private val hour = 3_600_000L
    private val root get() = folder.root.resolve("rides")
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun FileRideStore.open(segment: String, address: String?, start: Long, hundredsOfMeters: Int, merge: Long = 0) {
        submit(RideCommand.Open(segment, 1, address, null, start, merge))
        val second = (start - T0) / 1_000
        submit(RideCommand.Append(segment, (0..hundredsOfMeters).map { fixAt(second + it * 5, east(origin, it * 100.0), speed = 20.0) }, emptyList()))
    }

    private fun FileRideStore.close(segment: String, end: Long) =
        submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, null, end))

    private fun FileRideStore.record(segment: String, address: String?, start: Long, hundredsOfMeters: Int, merge: Long = 0) {
        open(segment, address, start, hundredsOfMeters, merge)
        close(segment, start + 60_000)
    }

    /** Both counters looking at the log after every step, as the app does. */
    private inner class Counters(private val store: FileRideStore) {
        var ofA = OdometerLedger()
        var ofB = OdometerLedger()

        suspend fun look() {
            store.flush()
            ofA = ofA.reconcile(a, store.rides.value)
            ofB = ofB.reconcile(b, store.rides.value)
        }

        suspend fun expect(metersOfA: Double, metersOfB: Double) {
            look()
            assertEquals("bike A", metersOfA, ofA.totalMeters, 1.0)
            assertEquals("bike B", metersOfB, ofB.totalMeters, 1.0)
        }
    }

    private fun FileRideStore.rideOf(segment: String) = rides.value.single { segment in it.segmentIds }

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
    fun ridesExpiringOrWithoutABikeChangeNothing() = runTest {
        val store = store()
        val counters = Counters(store)
        store.record("a1", a, T0, 10)
        store.record("n1", null, T0 + hour, 10)
        counters.expect(1_000.0, 0.0)
        store.submit(RideCommand.ApplyRetention(com.opensab.domain.ride.store.RideRetention.ONE_YEAR, T0 + 400 * 24 * hour))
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
