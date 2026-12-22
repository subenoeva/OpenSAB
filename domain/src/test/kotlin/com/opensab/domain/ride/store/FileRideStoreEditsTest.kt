package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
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
