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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A ride store on the virtual clock, with the filter in the hands of the test. */
@OptIn(ExperimentalCoroutinesApi::class)
open class TrialRig {

    @get:Rule
    val folder = TemporaryFolder()

    val origin = LatLon(42.5, -8.8)
    val root get() = folder.root.resolve("rides")
    val trials get() = root.resolve(".trials")
    var nextId = 0

    /** How far the phone's clock is from the virtual time, to make a timer early or late. */
    var skewMillis = 0L
    fun TestScope.clock() = T0 + testScheduler.currentTime + skewMillis

    /** Every ride is kept unless a test says otherwise, so the ones about where a ride lives do not depend on the filter. */
    var policy: ShortRidePolicy = ShortRidePolicy.KeepAll
    var ask: suspend () -> ShortRidePolicy = { policy }
    val atLeastOneKm = ShortRidePolicy.AtLeast(1_000.0, joinWindowMillis = 15 * 60_000L)

    /** When set, writing to a track leaves that many bytes of the batch and fails. */
    var failing: ((File, ByteArray) -> Int)? = null

    /** The next ride gets no id: the only thing that can fail before there is a ride. */
    var failNextId = false

    /** A store that can die: its timers die with it. */
    inner class Process(scope: TestScope) {
        private val job = SupervisorJob(scope.backgroundScope.coroutineContext.job)
        val store = FileRideStore(
            root,
            CoroutineScope(scope.backgroundScope.coroutineContext + job),
            now = { scope.clock() },
            shortRides = { ask() },
            appendTrack = { file, bytes ->
                val written = failing?.invoke(file, bytes)
                FileOutputStream(file, true).use { it.write(bytes, 0, written ?: bytes.size) }
                if (written != null) throw IOException("the disk is full")
            },
        ) {
            if (failNextId) {
                failNextId = false
                throw IOException("no id")
            }
            "id${nextId++}"
        }
        fun die() = job.cancel()
    }

    fun TestScope.open(
        store: FileRideStore,
        id: String,
        window: Long = 15 * 60_000L,
        start: Long = clock(),
        vehicle: String = "F8:55",
        onTrial: Boolean = true,
        byRider: Boolean = false,
    ) = store.submit(RideCommand.Open(id, 1, vehicle, null, start, window, startsNewRide = byRider, onTrial = onTrial))

    /** [hundreds] hundred metres, a fix each 100 m. */
    fun TestScope.append(store: FileRideStore, id: String, hundreds: Int, from: LatLon = origin) =
        store.submit(
            RideCommand.Append(id, (0..hundreds).map { fixAt((clock() - T0) / 1_000 + it * 5, east(from, it * 100.0), speed = 20.0) }, emptyList())
        )

    fun TestScope.close(store: FileRideStore, id: String, canBeShort: Boolean = true, kind: CloseKind = CloseKind.SESSION_CLOSED) =
        store.submit(RideCommand.Close(id, kind, null, clock(), canBeShort))

    /** A whole ride of a minute. Checks that it is out of the log until it closes, unless it is not [hidden]. */
    suspend fun TestScope.ride(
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

    fun trial(rideId: String): RideTrial? =
        trials.resolve(rideId).resolve("trial.json").takeIf { it.exists() }?.let { RideJson.decodeTrial(it.readText()) }

    /** Everything handed to [FileRideStore.saved] from now on. */
    fun TestScope.listen(store: FileRideStore): List<RideDocument> = mutableListOf<RideDocument>().also { heard ->
        backgroundScope.launch { store.saved.collect { heard += it } }
        runCurrent()
    }

    /** The segments of each ride in the log, oldest first. */
    suspend fun FileRideStore.logged(): List<List<String>> {
        flush()
        return rides.value.reversed().map { it.segmentIds }
    }

    /** The folders under `.trials`, the ones on their way out too. */
    fun onTrial(): List<String> = trials.listFiles().orEmpty().map { it.name }.sorted()

    suspend fun FileRideStore.fixes(rideId: String): Int = load(rideId)!!.segments.sumOf { it.fixes.size }

    fun contents(dir: File): Map<String, List<Byte>> =
        dir.walk().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes().toList() }

    /** Something takes the place of the next ride in the log, so it cannot be moved there. */
    fun block(): File {
        val obstacle = root.resolve("id$nextId")
        assertTrue(obstacle.mkdirs())
        obstacle.resolve("taken").writeText("x")
        return obstacle
    }

    fun isHiddenAndKept(ride: String, vararg segments: String) {
        assertEquals(listOf(ride), onTrial())
        val dir = trials.resolve(ride)
        assertFalse(dir.resolve("trial.json").exists())
        assertEquals(segments.toList(), dir.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted())
    }

    /** Lets the virtual time get to [instant], whatever the phone's clock says, and runs what is due. */
    fun TestScope.advanceTo(instant: Long) {
        advanceTimeBy(instant - T0 - testScheduler.currentTime)
        runCurrent()
    }

    /** A ride left on trial. Returns the last instant a session can join it. */
    suspend fun TestScope.waitingRide(store: FileRideStore, id: String = "a", hundreds: Int = 5, vehicle: String = "F8:55"): Long {
        ride(store, id, hundreds, vehicle = vehicle)
        return trial(holder(id)!!)!!.untilMillis
    }

    /** The ride on trial that has [segment], or null when none has. */
    fun holder(segment: String): String? = onTrial().singleOrNull { trials.resolve(it).resolve(segment).isDirectory }

    val after500m get() = east(origin, 500.0)
}
