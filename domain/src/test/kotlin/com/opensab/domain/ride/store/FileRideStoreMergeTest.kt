package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FileRideStoreMergeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val origin = LatLon(42.5, -8.8)
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(folder.root.resolve("rides"), backgroundScope) { "id${nextId++}" }

    private val root get() = folder.root.resolve("rides")
    private val barrier get() = root.resolve("merge-barrier.json")

    /** [newRide] as the rider's own start; [fixes] may be none, and [satelliteAhead] seconds off the phone's clock. */
    private fun FileRideStore.ride(
        segment: String,
        fromSecond: Long,
        at: LatLon,
        window: Long = 15 * 60_000L,
        vehicle: String = "F8:55",
        kind: CloseKind = CloseKind.SESSION_CLOSED,
        newRide: Boolean = false,
        fixes: Int = 10,
        satelliteAhead: Long = 0,
    ) {
        submit(RideCommand.Open(segment, 1, vehicle, null, T0 + fromSecond * 1_000, if (newRide) 0 else window, startsNewRide = newRide))
        if (fixes > 0) {
            submit(RideCommand.Append(segment, (0 until fixes).map { fixAt(fromSecond + satelliteAhead + it, east(at, it * 10.0), speed = 10.0) }, emptyList()))
        }
        submit(RideCommand.Close(segment, kind, null, T0 + (fromSecond + 10) * 1_000))
    }

    /** The segments of each ride, oldest first. */
    private suspend fun FileRideStore.grouped(): List<List<String>> {
        flush()
        return rides.value.reversed().map { it.segmentIds }
    }

    @Test
    fun endingAndStartingLeavesTwoRides() = runTest {
        val store = store()
        store.ride("a", 0, origin, kind = CloseKind.RIDER_ENDED)
        store.ride("b", 20, origin, newRide = true)

        assertEquals(listOf(listOf("a"), listOf("b")), store.grouped())
    }

    @Test
    fun aReconnectionAfterEndingIsANewRide() = runTest {
        val store = store()
        store.ride("a", 0, origin, kind = CloseKind.RIDER_ENDED)
        store.ride("b", 20, origin)

        assertEquals(listOf(listOf("a"), listOf("b")), store.grouped())
        assertEquals(CloseKind.RIDER_ENDED, store.load("id0")!!.segments.single().document!!.closeKind)
    }

    @Test
    fun anEmptyRideTheRiderEndedStillStopsTheMerge() = runTest {
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, kind = CloseKind.RIDER_ENDED, fixes = 0)
        store.ride("c", 120, origin)

        assertEquals(listOf(listOf("a"), listOf("c")), store.grouped())
    }

    @Test
    fun deletingTheEndedRideDoesNotLetTheOneBeforeGoOn() = runTest {
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, window = 0, kind = CloseKind.RIDER_ENDED)
        store.flush()
        store.submit(RideCommand.Delete(store.rides.value.first().id))
        store.ride("c", 120, origin)

        assertEquals(listOf(listOf("a"), listOf("c")), store.grouped())
    }

    @Test
    fun aRideTheRiderStartedCanBeContinued() = runTest {
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, newRide = true)
        store.ride("c", 120, origin)

        assertEquals(listOf(listOf("a"), listOf("b", "c")), store.grouped())
    }

    @Test
    fun aRideTheRiderStartedIsLeftAloneFarAwayOrWithTheClockWellBack() = runTest {
        val far = store()
        far.ride("a", 0, origin, newRide = true)
        far.ride("b", 60, east(origin, 1_100.0))
        assertEquals(listOf(listOf("a"), listOf("b")), far.grouped())

        folder.root.resolve("rides").deleteRecursively()
        val back = store()
        back.ride("c", 2_000, origin)
        back.ride("d", 2_000 - 16 * 60, origin)
        assertEquals(listOf(listOf("d"), listOf("c")), back.grouped())

        folder.root.resolve("rides").deleteRecursively()
        val little = store()
        little.ride("e", 2_000, origin)
        little.ride("f", 1_940, origin)
        assertEquals(1, little.grouped().size)
    }

    @Test
    fun aRideTheRiderStartedWithoutAFixStillStopsTheMerge() = runTest {
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, newRide = true, fixes = 0)
        store.ride("c", 120, origin)

        assertEquals(listOf(listOf("a"), listOf("c")), store.grouped())
    }

    @Test
    fun startingAfterALowBatteryIsANewRideAndReconnectingInsteadIsNot() = runTest {
        val started = store()
        started.ride("a", 0, origin, kind = CloseKind.LOW_BATTERY)
        started.ride("b", 60, origin, newRide = true)
        assertEquals(listOf(listOf("a"), listOf("b")), started.grouped())

        // A start called off before it opened sends nothing to the store.
        folder.root.resolve("rides").deleteRecursively()
        val reconnected = store()
        reconnected.ride("c", 0, origin, kind = CloseKind.LOW_BATTERY)
        reconnected.ride("d", 60, origin)
        assertEquals(listOf(listOf("c", "d")), reconnected.grouped())
    }

    @Test
    fun aRideEndedWhilePausedAndReconnectedGoesOnIfItIsNear() = runTest {
        val pause = RideEvent.Marker(T0 + 10_000, null, null, MarkerKind.RIDER_PAUSED, fixIndex = 10)
        for ((meters, rides) in listOf(500.0 to 1, 1_200.0 to 2)) {
            folder.root.resolve("rides").deleteRecursively()
            val store = store()
            store.submit(RideCommand.Open("a", 1, "F8:55", null, T0, 0))
            store.submit(RideCommand.Append("a", (0 until 10).map { fixAt(it.toLong(), east(origin, it * 10.0), speed = 10.0) }, listOf(pause)))
            store.submit(RideCommand.Close("a", CloseKind.SESSION_CLOSED, null, T0 + 60_000))
            store.ride("b", 120, east(origin, meters))

            assertEquals("$meters m", rides, store.grouped().size)
        }
    }

    @Test
    fun theBarrierOutlivesTheStore() = runTest {
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, kind = CloseKind.RIDER_ENDED, fixes = 0)
        store.flush()

        val next = store()
        next.ride("c", 120, origin)

        assertEquals(listOf(listOf("a"), listOf("c")), next.grouped())
    }

    @Test
    fun theBarrierCoversASegmentRecoveredWithTheSatelliteClockAhead() = runTest {
        val store = store()
        store.ride("a", 0, origin, kind = CloseKind.RIDER_ENDED, satelliteAhead = 30)
        store.flush()
        // The process died between the two writes.
        assertTrue(root.resolve("id0/a/segment.json").delete())

        val next = store()
        next.ride("b", 60, origin)

        assertEquals(listOf(listOf("a"), listOf("b")), next.grouped())
        assertEquals(CloseKind.TRUNCATED, next.load("id0")!!.segments.single().document!!.closeKind)
    }

    @Test
    fun aRideWithoutItsCloseCanBeContinued() = runTest {
        val store = store()
        store.submit(RideCommand.Open("a", 1, "F8:55", null, T0, 0))
        store.submit(RideCommand.Append("a", listOf(fixAt(0, origin), fixAt(9, east(origin, 90.0))), emptyList()))
        store.flush()

        val next = store()
        next.flush()
        // A recovered segment does not say its motorcycle, but its ride does.
        next.ride("b", 60, origin)

        assertEquals(listOf(listOf("a", "b")), next.grouped())
    }

    @Test
    fun aBarrierThatCannotBeReadIsNone() = runTest {
        root.mkdirs()
        barrier.writeText("{")
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin)

        assertEquals(listOf(listOf("a", "b")), store.grouped())
    }

    @Test
    fun aBarrierThatCannotBeWrittenDoesNotStopTheClose() = runTest {
        // A folder holds its name, and it is not empty.
        barrier.resolve("something").mkdirs()
        val store = store()
        store.ride("a", 0, origin)
        store.ride("b", 60, origin, kind = CloseKind.RIDER_ENDED, window = 0)
        store.submit(RideCommand.Delete("id1"))
        store.ride("c", 120, origin)

        assertEquals("it still holds while the process lives", listOf(listOf("a"), listOf("c")), store.grouped())
    }

    @Test
    fun joiningByHandIgnoresTheBarrier() = runTest {
        val store = store()
        store.ride("a", 0, origin, kind = CloseKind.RIDER_ENDED)
        store.ride("b", 60, origin)
        store.flush()
        store.submit(RideCommand.JoinWithPrevious(store.rides.value.first().id))

        assertEquals(listOf(listOf("a", "b")), store.grouped())
    }

    @Test
    fun aSessionSoonAfterAndNearbyJoinsThePreviousRide() = runTest {
        val store = store()
        store.ride("a", fromSecond = 0, at = origin)
        store.ride("b", fromSecond = 600, at = east(origin, 200.0))
        store.flush()

        assertEquals(listOf("a", "b"), store.rides.value.single().segmentIds)
    }

    @Test
    fun aSessionAfterTheWindowStartsANewRide() = runTest {
        val store = store()
        store.ride("a", fromSecond = 0, at = origin)
        store.ride("b", fromSecond = 1_200, at = east(origin, 200.0))
        store.flush()

        assertEquals(2, store.rides.value.size)
    }

    @Test
    fun withoutAFixForTwoMinutesItJoinsByTime() = runTest {
        val store = store()
        store.ride("a", fromSecond = 0, at = origin)
        store.submit(RideCommand.Open("b", 1, "F8:55", null, T0 + 300_000, 15 * 60_000L))
        store.flush()
        advanceTimeBy(2 * 60_000L + 1)
        runCurrent()
        store.submit(RideCommand.Append("b", listOf(fixAt(500, east(origin, 9_000.0))), emptyList()))
        store.submit(RideCommand.Close("b", CloseKind.SESSION_CLOSED, null, T0 + 501_000))
        store.flush()

        assertEquals(listOf("a", "b"), store.rides.value.single().segmentIds)
    }

    @Test
    fun joiningARideWithThePreviousMovesItsSegments() = runTest {
        val store = store()
        store.ride("a", fromSecond = 0, at = origin, window = 0)
        store.ride("b", fromSecond = 60, at = east(origin, 200.0), window = 0)
        store.flush()
        val newer = store.rides.value.first()

        store.submit(RideCommand.JoinWithPrevious(newer.id))
        store.flush()

        val joined = store.rides.value.single()
        assertEquals(listOf("a", "b"), joined.segmentIds)
        assertEquals(20, store.load(joined.id)!!.segments.sumOf { it.fixes.size })
    }

    @Test
    fun splittingASegmentMakesItARideOfItsOwn() = runTest {
        val store = store()
        store.ride("a", fromSecond = 0, at = origin)
        store.ride("b", fromSecond = 60, at = east(origin, 200.0))
        store.flush()

        store.submit(RideCommand.SplitSegment(store.rides.value.single().id, "b"))
        store.flush()

        assertEquals(listOf(listOf("b"), listOf("a")), store.rides.value.map { it.segmentIds })
        assertEquals(90.0, store.rides.value.last().summary!!.distanceMeters, 0.5)
    }
}
