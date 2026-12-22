package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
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
