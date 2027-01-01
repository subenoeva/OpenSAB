package com.opensab.app.source.ai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

class LocalModelLibraryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var directory: File
    private var replace: (File, File) -> Unit = ::replaceAtomically

    private val imported: File get() = File(directory, "imported")
    private val installFolders: Set<String> get() = imported.list().orEmpty().toSet()
    private val selection: File get() = File(directory, "models.json")

    @Before
    fun setUp() {
        directory = tempFolder.newFolder("ai")
    }

    /** What the next start of the app finds. */
    private fun reopen(): LocalModelLibrary = LocalModelLibrary(
        directory = directory,
        official = testModelStore(directory),
        openStore = { testModelStore(it) },
        replaceFile = { from, to -> replace(from, to) },
    )

    private fun installOfficial(bytes: ByteArray = liteRtLmBytes(fill = 0x01), name: String = "official") {
        runBlocking {
            assertTrue(testModelStore(directory).importFrom(name) { ByteArrayInputStream(bytes) }.isSuccess)
        }
    }

    private fun LocalModelLibrary.install(
        bytes: ByteArray = liteRtLmBytes(),
        name: String = "mine.litertlm",
    ): String = runBlocking {
        val install = createInstall()
        assertTrue(install.store.importFrom(name) { ByteArrayInputStream(bytes) }.isSuccess)
        install.installId
    }

    private fun LocalModelLibrary.installCandidate(
        bytes: ByteArray = liteRtLmBytes(),
        name: String = "mine.litertlm",
    ): String = install(bytes, name).also { runBlocking { assertTrue(register(it)) } }

    private fun LocalModelLibrary.installApproved(
        bytes: ByteArray = liteRtLmBytes(),
        name: String = "mine.litertlm",
    ): String = installCandidate(bytes, name).also { runBlocking { assertTrue(approve(it)) } }

    /** Which model is which, without the generation, which a new start counts again. */
    private fun LocalModelLibrary.roles(): List<String?> = models.value.let {
        listOf(it.active?.name, it.official?.displayName, it.approved?.installId, it.candidate?.installId)
    }

    /** The process dies inside a write: nothing after it runs, and nothing catches it. */
    private class ProcessDeath : Error()

    private fun dyingBeforeTheMove() {
        replace = { _, _ -> throw ProcessDeath() }
    }

    private fun dyingAfterTheMove() {
        replace = { from, to ->
            replaceAtomically(from, to)
            throw ProcessDeath()
        }
    }

    private fun failingToWrite() {
        replace = { _, _ -> throw IOException("read-only") }
    }

    private fun expectDeath(block: suspend () -> Unit) {
        val died = try {
            runBlocking { block() }
            false
        } catch (_: ProcessDeath) {
            true
        }
        assertTrue("the write never happened", died)
        replace = ::replaceAtomically
    }

    @Test
    fun aFolderFromTheLastReleaseKeepsItsModelInUse() {
        val bytes = liteRtLmBytes()
        val model = File(directory, "model.litertlm").apply { writeBytes(bytes) }
        File(directory, "model.meta").writeText("""{"displayName":"OpenSAB Assist","catalogId":"assist"}""")

        val library = reopen()

        assertEquals(ModelSlot.OFFICIAL, library.models.value.active)
        val descriptor = library.activeModelDescriptor()!!
        assertEquals("OpenSAB Assist", descriptor.displayName)
        assertEquals("assist", descriptor.catalogId)
        assertEquals(model.absolutePath, descriptor.file.absolutePath)
        assertEquals(setOf("model.litertlm", "model.meta"), directory.list()!!.toSet())
        assertArrayEquals(bytes, model.readBytes())
    }

    @Test
    fun aCandidateIsNeverInUseEvenIfItIsTheOnlyModel() {
        val library = reopen()
        val id = library.installCandidate()

        for (each in listOf(library, reopen())) {
            assertNull(each.models.value.active)
            assertNull(each.activeModelDescriptor())
            assertEquals(id, each.models.value.candidate?.installId)
        }
    }

    @Test
    fun anApprovedModelIsInUseAfterARestart() {
        val officialBytes = liteRtLmBytes(fill = 0x01)
        installOfficial(officialBytes)
        val library = reopen()
        val id = library.installApproved(liteRtLmBytes(fill = 0x02))

        for (each in listOf(library, reopen())) {
            assertEquals(listOf("IMPORTED", "official", id, null), each.roles())
            assertEquals("mine.litertlm", each.activeModelDescriptor()?.displayName)
            assertArrayEquals(liteRtLmBytes(fill = 0x02), each.activeModelDescriptor()!!.file.readBytes())
        }
        assertArrayEquals(officialBytes, File(directory, "model.litertlm").readBytes())
    }

    @Test
    fun aNewCandidateReplacesOnlyTheOldCandidate() {
        val library = reopen()
        val a = library.installApproved()
        val b = library.installCandidate()
        assertEquals(setOf(a, b), installFolders)

        val c = library.installCandidate()

        assertEquals(listOf("IMPORTED", null, a, c), library.roles())
        assertEquals(setOf(a, c), installFolders)
    }

    @Test
    fun approvingDeletesTheModelItReplaces() {
        val library = reopen()
        library.installApproved()
        val b = library.installApproved()

        assertEquals(setOf(b), installFolders)
        assertEquals(listOf("IMPORTED", null, b, null), library.roles())
    }

    @Test
    fun approvingAnInstallThatIsNotThereDoesNothing() {
        val library = reopen()
        library.installCandidate()
        val before = library.models.value

        assertFalse(runBlocking { library.approve("other") })

        assertEquals(before, library.models.value)
    }

    @Test
    fun theSameFileTwiceIsTwoInstalls() {
        val library = reopen()
        val a = library.installApproved()
        val b = library.install()
        val modelA = File(imported, "$a/model.litertlm")
        assertTrue(File(imported, "$b/model.litertlm").setLastModified(modelA.lastModified()))

        // Registered, then the process dies before the trial.
        runBlocking { assertTrue(library.register(b)) }
        assertEquals(listOf("IMPORTED", null, a, b), reopen().roles())

        // Copied, and the process dies before it is registered.
        val c = reopen().install()
        assertTrue(c in installFolders)
        assertEquals(listOf("IMPORTED", null, a, b), reopen().roles())
        assertEquals(setOf(a, b), installFolders)
    }

    @Test
    fun dyingAroundAWriteLeavesTheOldStateOrTheNewOne() {
        installOfficial()
        val library = reopen()
        val a = library.installApproved()
        val b = library.installCandidate()

        val c = library.install()
        dyingBeforeTheMove()
        expectDeath { library.register(c) }
        assertEquals(listOf("IMPORTED", "official", a, b), reopen().roles())
        assertEquals(setOf(a, b), installFolders)

        val second = reopen()
        val d = second.install()
        dyingAfterTheMove()
        expectDeath { second.register(d) }
        assertEquals(listOf("IMPORTED", "official", a, d), reopen().roles())
        assertEquals(setOf(a, d), installFolders)

        val third = reopen()
        dyingBeforeTheMove()
        expectDeath { third.approve(d) }
        assertEquals(listOf("IMPORTED", "official", a, d), reopen().roles())
        assertEquals(setOf(a, d), installFolders)

        val fourth = reopen()
        dyingAfterTheMove()
        expectDeath { fourth.approve(d) }
        assertEquals(listOf("IMPORTED", "official", d, null), reopen().roles())
        assertEquals(setOf(d), installFolders)
    }

    @Test
    fun aFailedWriteChangesNothing() {
        val library = reopen()
        val a = library.installApproved()
        val b = library.installCandidate()
        val c = library.install()
        val before = library.models.value
        failingToWrite()

        assertFalse(runBlocking { library.register(c) })
        assertFalse(runBlocking { library.approve(b) })

        assertEquals(before, library.models.value)
        assertEquals(setOf(a, b, c), installFolders)
    }

    @Test
    fun aVanishedImportedModelGivesWayToTheOfficialOneWithANewGeneration() {
        installOfficial()
        val library = reopen()
        library.installApproved()
        val inUse = library.activeModelDescriptor()!!

        assertTrue(inUse.file.delete())

        assertTrue(library.currentGeneration() > inUse.generation)
        assertEquals("official", library.activeModelDescriptor()?.displayName)
        assertEquals(library.currentGeneration(), library.activeModelDescriptor()?.generation)
        assertEquals(ModelSlot.OFFICIAL, library.models.value.active)
    }

    @Test
    fun twoModelsWithTheSameNameAndSizeAreTwoEmissions() {
        val library = reopen()
        library.installApproved(liteRtLmBytes(fill = 0x02))
        val b = library.installCandidate(liteRtLmBytes(fill = 0x03))
        val seen = mutableListOf<LocalModels>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { library.models.collect { seen += it } }

        assertTrue(runBlocking { library.approve(b) })
        scope.cancel()

        assertNotNull(seen.first().approved)
        assertEquals(seen.first().approved?.descriptor?.sizeBytes, seen.last().approved?.descriptor?.sizeBytes)
        assertNotEquals(seen.first(), seen.last())
        assertTrue(seen.last().generation > seen.first().generation)
    }

    @Test
    fun goingBackToTheOfficialModelKeepsTheImportedOne() {
        installOfficial()
        val library = reopen()
        val id = library.installApproved()

        assertTrue(runBlocking { library.useOfficial() })

        assertEquals(listOf("OFFICIAL", "official", id, null), library.roles())
        val restarted = reopen()
        assertEquals(listOf("OFFICIAL", "official", id, null), restarted.roles())
        assertTrue(runBlocking { restarted.approve(id) })
        assertEquals(ModelSlot.IMPORTED, restarted.models.value.active)
    }

    @Test
    fun thereIsNoGoingBackWithoutAnOfficialModel() {
        val library = reopen()
        val id = library.installApproved()

        assertFalse(runBlocking { library.useOfficial() })

        assertEquals(listOf("IMPORTED", null, id, null), library.roles())
    }

    /** An official model if asked for, A approved and in use, and B waiting. */
    private class Setup(val library: LocalModelLibrary, val a: String, val b: String)

    private fun setup(withOfficial: Boolean = true, officialInUse: Boolean = false): Setup {
        directory = tempFolder.newFolder()
        if (withOfficial) installOfficial()
        val library = reopen()
        val a = library.installApproved()
        val b = library.installCandidate()
        if (officialInUse) runBlocking { assertTrue(library.useOfficial()) }
        return Setup(library, a, b)
    }

    @Test
    fun deletingLeavesInUseWhatTheSpecSays() {
        fun check(what: String, setup: Setup, expected: ModelSlot?, delete: suspend LocalModelLibrary.() -> Boolean) {
            assertTrue(what, runBlocking { setup.library.delete() })
            assertEquals(what, expected, setup.library.models.value.active)
            assertEquals("$what, after a restart", expected, reopen().models.value.active)
        }
        setup().let { check("approved in use", it, ModelSlot.OFFICIAL) { delete(ModelSlot.IMPORTED, it.a) } }
        setup(withOfficial = false).let {
            check("approved in use, no official", it, null) { delete(ModelSlot.IMPORTED, it.a) }
            assertEquals(it.b, it.library.models.value.candidate?.installId)
        }
        setup(officialInUse = true).let {
            check("approved, not in use", it, ModelSlot.OFFICIAL) { delete(ModelSlot.IMPORTED, it.a) }
        }
        setup().let { check("candidate", it, ModelSlot.IMPORTED) { delete(ModelSlot.IMPORTED, it.b) } }
        setup(officialInUse = true).let { check("official in use", it, null) { delete(ModelSlot.OFFICIAL) } }
        setup().let { check("official, not in use", it, ModelSlot.IMPORTED) { delete(ModelSlot.OFFICIAL) } }
    }

    @Test
    fun deletingAnInstallThatWasReplacedDoesNothing() {
        val setup = setup()
        val before = setup.library.models.value

        assertFalse(runBlocking { setup.library.delete(ModelSlot.IMPORTED, "old") })

        assertEquals(before, setup.library.models.value)
        assertEquals(setOf(setup.a, setup.b), installFolders)
    }

    private class Transition(
        val name: String,
        val officialInUse: Boolean,
        val run: suspend (Setup) -> Boolean,
        /** `active`, `approved`, `candidate` and the folders afterwards. */
        val after: (Setup) -> List<Any?>,
    )

    private val otherWrites = listOf(
        Transition("use the official", false, { it.library.useOfficial() }) {
            listOf("OFFICIAL", it.a, it.b, setOf(it.a, it.b))
        },
        Transition("delete the approved in use", false, { it.library.delete(ModelSlot.IMPORTED, it.a) }) {
            listOf("OFFICIAL", null, it.b, setOf(it.b))
        },
        Transition("delete the approved not in use", true, { it.library.delete(ModelSlot.IMPORTED, it.a) }) {
            listOf("OFFICIAL", null, it.b, setOf(it.b))
        },
        Transition("delete the candidate", false, { it.library.delete(ModelSlot.IMPORTED, it.b) }) {
            listOf("IMPORTED", it.a, null, setOf(it.a))
        },
    )

    private fun LocalModelLibrary.found(): List<Any?> = models.value.let {
        listOf(it.active?.name, it.approved?.installId, it.candidate?.installId, installFolders)
    }

    @Test
    fun dyingAroundEveryOtherWriteLeavesTheOldStateOrTheNewOne() {
        for (transition in otherWrites) {
            val before = setup(officialInUse = transition.officialInUse)
            val old = before.library.found()
            dyingBeforeTheMove()
            expectDeath { transition.run(before) }
            assertEquals("${transition.name}: dead before", old, reopen().found())

            val after = setup(officialInUse = transition.officialInUse)
            dyingAfterTheMove()
            expectDeath { transition.run(after) }
            assertEquals("${transition.name}: dead after", transition.after(after), reopen().found())
        }
    }

    @Test
    fun aSelectionThatCannotBeWrittenChangesNothing() {
        for (transition in otherWrites) {
            val setup = setup(officialInUse = transition.officialInUse)
            val before = setup.library.models.value
            val found = setup.library.found()
            failingToWrite()

            assertFalse(transition.name, runBlocking { transition.run(setup) })

            assertEquals(transition.name, before, setup.library.models.value)
            assertEquals(transition.name, before.generation, setup.library.currentGeneration())
            replace = ::replaceAtomically
            assertEquals(transition.name, found, reopen().found())
        }
    }

    @Test
    fun choosingTheModelAlreadyChosenWritesNothing() {
        val setup = setup(officialInUse = true)
        failingToWrite()

        assertTrue(runBlocking { setup.library.useOfficial() })
    }

    @Test
    fun damagedStateFallsBackToTheOfficialModelAndDeletesNothing() {
        val setup = setup()
        assertTrue(File(imported, "${setup.a}/model.litertlm").setLastModified(2_000_000L))
        assertTrue(File(imported, "${setup.b}/model.litertlm").setLastModified(1_000_000L))
        selection.writeText("{")

        val library = reopen()

        assertEquals(listOf("OFFICIAL", "official", null, setup.a), library.roles())
        assertEquals(setOf(setup.a, setup.b), installFolders)
    }

    @Test
    fun anInstallIdThatIsAPathIsIgnored() {
        installOfficial()
        val outside = File(directory, "x/model.litertlm").apply {
            parentFile!!.mkdirs()
            writeBytes(liteRtLmBytes())
        }
        selection.writeText("""{"active":"imported","approved":"../x"}""")

        val library = reopen()

        assertEquals(listOf("OFFICIAL", "official", null, null), library.roles())
        assertFalse(runBlocking { library.delete(ModelSlot.IMPORTED, "../x") })
        runBlocking { library.discard("../x") }
        library.installApproved()
        assertTrue(outside.isFile)
    }
}
