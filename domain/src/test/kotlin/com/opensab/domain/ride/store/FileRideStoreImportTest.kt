package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.pausedRide
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class FileRideStoreImportTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = folder.root.resolve("rides")
    private var nextId = 0

    private fun TestScope.store() = FileRideStore(root, backgroundScope) { "id${nextId++}" }

    private fun ride(id: String, vararg segments: String) = RideToImport(
        RideDocument(id = id, title = "T $id", favorite = true, segmentIds = segments.toList()),
        segments.mapIndexed { n, segment ->
            val fixes = (0..9).map { fixAt(n * 100L + it, east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0) }
            SegmentToImport(SegmentDocument(segment, startMillis = fixes.first().timeMillis, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED), fixes, emptyList())
        },
    )

    private fun names() = root.listFiles().orEmpty().map { it.name }.sorted()

    @Test
    fun nothingShowsUntilTheCommitAndThenEverythingDoes() = runTest {
        val store = store()
        val staged = store.stage(sequenceOf(ride("a", "a1", "a2"), ride("b", "b1")))
        store.flush()
        assertEquals(emptyList<RideDocument>(), store.rides.value)
        assertEquals(listOf("a", "b"), staged.rides.map { it.id })

        store.commit(staged)
        store.discard(staged)
        store.flush()

        assertEquals(listOf("a", "b"), names())
        val a = store.load("a")!!
        assertEquals("T a", a.document.title)
        assertEquals(180.0, a.document.summary!!.distanceMeters, 0.5)
        assertEquals(10, a.segments.first().document!!.fixCount)
        assertEquals(ride("a", "a1").segments.single().fixes.map { it.timeMillis }, a.segments.first().fixes.map { it.timeMillis })
    }

    /** The filter is for what the phone records by itself. */
    @Test
    fun anImportedShortRideIsNotFiltered() = runTest {
        val store = FileRideStore(root, backgroundScope, shortRides = { ShortRidePolicy.AtLeast(1_000.0, 0) }) { "id${nextId++}" }
        store.commit(store.stage(sequenceOf(ride("a", "a1", "a2"))))
        store.flush()

        assertEquals(180.0, store.rides.value.single().summary!!.distanceMeters, 0.5)
    }

    @Test
    fun anImportedPauseCountsAsLittleAsARecordedOne() = runTest {
        val pieces = pausedRide().map { it.fixes }
        val events = listOf(RideEvent.Marker(T0, null, null, MarkerKind.RIDER_PAUSED, fixIndex = pieces.first().size))
        val store = store()
        store.submit(RideCommand.Open("recorded", 1, null, null, T0, 0))
        store.submit(RideCommand.Append("recorded", pieces.flatten(), events))
        store.submit(RideCommand.Close("recorded", CloseKind.SESSION_CLOSED, null, pieces.last().last().timeMillis))
        val document = SegmentDocument("s", startMillis = T0, endMillis = pieces.last().last().timeMillis, closeKind = CloseKind.SESSION_CLOSED)
        // As a backup brings them, with the precision of a track.
        store.flush()
        val fixes = store.load("id0")!!.segments.single().fixes

        store.commit(store.stage(sequenceOf(RideToImport(RideDocument("imported", segmentIds = listOf("s")), listOf(SegmentToImport(document, fixes, events))))))

        val summary = store.load("imported")!!.document.summary!!
        assertEquals(2_000.0, summary.distanceMeters, 5.0)
        assertEquals(store.load("id0")!!.document.summary, summary)
    }

    @Test
    fun aRideAlreadyHereIsLeftAsItIs() = runTest {
        val store = store()
        store.commit(store.stage(sequenceOf(ride("a", "a1"))))
        store.submit(RideCommand.Rename("a", "mine"))

        val staged = store.stage(sequenceOf(ride("a", "a1"), ride("joined", "a1"), ride("c", "c1"), ride("c", "c1")))
        store.commit(staged)

        assertEquals(3, staged.alreadyPresent)
        assertEquals(setOf("a", "c"), store.rides.value.map { it.id }.toSet())
        assertEquals("mine", store.load("a")!!.document.title)
    }

    @Test
    fun aRideThatFailsHalfWayLeavesNothing() = runTest {
        val store = store()
        val broken = sequence { yield(ride("a", "a1")); throw IOException("cut") }
        try {
            store.stage(broken)
            fail("expected the failure to surface")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun discardingRemovesTheStage() = runTest {
        val store = store()
        store.discard(store.stage(sequenceOf(ride("a", "a1"))))
        store.flush()
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun aStageLeftByADeadProcessIsDroppedAndACommittedOneIsFinished() = runTest {
        val store = store()
        val dropped = store.stage(sequenceOf(ride("a", "a1")))
        val finished = store.stage(sequenceOf(ride("b", "b1"), ride("c", "c1")))
        root.resolve(finished.folder).resolve(FileRideStore.COMMITTED).writeText("")
        assertTrue(root.resolve(finished.folder).resolve(FileRideStore.STAGED).resolve("c").renameTo(root.resolve("c")))
        assertTrue(root.resolve(dropped.folder).exists())

        val next = store()
        assertTrue(next.isCommitted(finished.folder))
        assertFalse(next.isCommitted(dropped.folder))
        next.forgetReceipts()
        next.flush()

        assertEquals(listOf("b", "c"), names())
        assertEquals(setOf("b", "c"), next.rides.value.map { it.id }.toSet())
    }

    /** An import that took effect and was cut before its rides moved, with [blocked] unable to. */
    private suspend fun TestScope.cutImport(blocked: String): StagedImport {
        val staged = store().run { stage(sequenceOf(ride("a", "a1"), ride("b", "b1"))) }
        root.resolve(staged.folder).resolve(FileRideStore.COMMITTED).writeText("")
        root.resolve(blocked).mkdirs()
        root.resolve(blocked).resolve("left").writeText("something else")
        return staged
    }

    @Test
    fun aRideWhosePlaceIsTakenWaitsAndIsTriedAgainAtEveryStart() = runTest {
        val staged = cutImport(blocked = "a")
        repeat(2) {
            val next = store()
            next.forgetReceipts()
            next.discard(staged)
            next.flush()
            assertEquals("the other one is not held back", listOf("b"), next.rides.value.map { it.id })
            assertEquals(1, next.waiting.value)
            assertTrue(root.resolve(staged.folder).resolve("rides/a/a1/track.bin").exists())
            assertEquals("what took the place is not touched", "something else", root.resolve("a/left").readText())
            assertEquals("it is not staged twice", 2, next.stage(sequenceOf(ride("a", "a1"), ride("b", "b1"))).alreadyPresent)
        }
        root.resolve("a").deleteRecursively()

        val last = store()
        last.forgetReceipts()
        last.flush()
        assertEquals(setOf("a", "b"), last.rides.value.map { it.id }.toSet())
        assertEquals(10, last.load("a")!!.segments.single().fixes.size)
        assertEquals(0, last.waiting.value)
        assertFalse(root.resolve(staged.folder).exists())
    }

    @Test
    fun anEmptyFolderInTheWayHoldsNothingAndGivesItsPlace() = runTest {
        cutImport(blocked = "a")
        root.resolve("a/left").delete()
        val next = store()
        next.forgetReceipts()
        next.flush()
        assertEquals(setOf("a", "b"), next.rides.value.map { it.id }.toSet())
        assertEquals(0, next.waiting.value)
    }

    @Test
    fun aCommitWhosePlaceIsTakenFailsWhole() = runTest {
        val store = store()
        val staged = store.stage(sequenceOf(ride("a", "a1"), ride("b", "b1")))
        root.resolve("b").mkdirs()
        root.resolve("b/left").writeText("something else")
        try {
            store.commit(staged)
            fail("said it was imported")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<RideDocument>(), store.rides.value)
        assertEquals(0, store.waiting.value)
        assertEquals(listOf("b"), names())
    }

    @Test
    fun deletingEveryRideDeletesTheOnesThatWait() = runTest {
        cutImport(blocked = "a")
        val next = store()
        next.submit(RideCommand.DeleteAll)
        next.flush()
        assertEquals(0, next.waiting.value)
        val last = store()
        last.flush()
        assertEquals(emptyList<RideDocument>(), last.rides.value)
    }

    @Test
    fun deletingEveryRideLeavesAStageAlone() = runTest {
        val store = store()
        val staged = store.stage(sequenceOf(ride("a", "a1")))
        store.submit(RideCommand.DeleteAll)
        store.commit(staged)
        store.discard(staged)
        store.flush()
        assertEquals(listOf("a"), names())
    }

    @Test
    fun aNameThatIsNotAnIdIsRefused() = runTest {
        val store = store()
        for (bad in listOf("../x", "", "a/b", ".import-x", "a".repeat(65))) {
            try {
                store.stage(sequenceOf(ride(bad, "s")))
                fail("accepted <$bad>")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertFalse(folder.root.resolve("x").exists())
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun aRideNamedLikeAnInternalFileIsOnlyARide() = runTest {
        for (name in listOf("committed", "rides", "track", "segment", "import-x")) {
            val before = store()
            before.stage(sequenceOf(ride(name, "s-$name"), ride("other-$name", "o-$name")))

            val next = store()
            next.flush()
            assertEquals("$name was never confirmed", emptyList<String>(), names())

            next.commit(next.stage(sequenceOf(ride(name, name))))
            assertEquals(listOf(name), store().also { it.flush() }.rides.value.map { it.id })
            root.deleteRecursively()
        }
    }
}
