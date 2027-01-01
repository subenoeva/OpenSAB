package com.opensab.app.source.ai

import com.opensab.domain.ai.AiLimits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

class LocalModelImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var directory: File
    private lateinit var library: LocalModelLibrary

    /** Every rename of an imported store goes through here. */
    private var move: (File, File) -> Boolean = { from, to -> from.renameTo(to) }
    private var freeBytes: () -> Long = { 10L * GIB }
    private var ramBytes: Long = 8L * GIB

    private val installFolders: Set<String> get() = File(directory, "imported").list().orEmpty().toSet()

    @Before
    fun setUp() {
        directory = tempFolder.newFolder("ai")
        library = reopen()
    }

    private fun reopen(dispatcher: CoroutineDispatcher = Dispatchers.IO): LocalModelLibrary = LocalModelLibrary(
        directory = directory,
        official = testModelStore(directory, dispatcher = dispatcher),
        openStore = { testModelStore(it, moveFile = { from, to -> move(from, to) }, dispatcher = dispatcher) },
        ioDispatcher = dispatcher,
    )

    private fun importerOf(
        document: () -> ModelDocument,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): LocalModelImporter = LocalModelImporter(
        library = library,
        opener = { document() },
        usableSpaceBytes = { freeBytes() },
        totalRamBytes = { ramBytes },
        isOutOfSpace = { it.message == DISK_FULL },
        ioDispatcher = dispatcher,
    )

    /** Serves [bytes], counting them, and lets a test step in before each read, at the end and on close. */
    private class Source(
        private val bytes: ByteArray,
        private val onRead: (served: Int) -> Unit = {},
        private val onEnd: () -> Unit = {},
        private val onClose: () -> Unit = {},
    ) : InputStream() {
        @Volatile
        var served = 0
            private set

        override fun read(): Int = throw AssertionError("reads come in blocks")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            onRead(served)
            if (served == bytes.size) {
                onEnd()
                return -1
            }
            val count = minOf(len, bytes.size - served)
            bytes.copyInto(b, off, served, served + count)
            served += count
            return count
        }

        override fun close() = onClose()
    }

    private fun import(importer: LocalModelImporter): ModelImportOutcome =
        runBlocking { withTimeout(5_000) { importer.importDocument("content://picked") } }

    private fun import(bytes: ByteArray, name: String? = "mine.litertlm", size: Long? = bytes.size.toLong()) =
        import(importerOf({ ModelDocument(name, size, Source(bytes)) }))

    /** Puts an approved model and a candidate there first, and checks that a refusal leaves both alone. */
    private fun assertRefused(problem: ModelImportProblem, document: () -> ModelDocument) {
        if (library.models.value.approved == null) {
            val approved = import(liteRtLmBytes(fill = 0x02)) as ModelImportOutcome.Imported
            runBlocking { assertTrue(library.approve(approved.installId)) }
            import(liteRtLmBytes(fill = 0x03))
        }
        val models = library.models.value
        val folders = installFolders
        val importer = importerOf(document)

        assertEquals(ModelImportOutcome.Failed(problem), import(importer))

        assertEquals(models, library.models.value)
        assertEquals(folders, installFolders)
        assertEquals(ModelImportState.Idle, importer.state.value)
    }

    @Test
    fun aPickedModelBecomesTheCandidate() {
        for ((bytes, name) in listOf(liteRtLmBytes(100) to "notes.bin", taskBytes(100) to "a.TASK")) {
            val importer = importerOf({ ModelDocument(name, 100L, Source(bytes)) })
            val seen = mutableListOf<ModelImportState>()
            val observer = CoroutineScope(Dispatchers.Unconfined).launch { importer.state.collect { seen += it } }

            val outcome = import(importer) as ModelImportOutcome.Imported
            observer.cancel()

            val candidate = library.models.value.candidate!!
            assertEquals(outcome.installId, candidate.installId)
            assertEquals(name, candidate.descriptor.displayName)
            assertArrayEquals(bytes, candidate.descriptor.file.readBytes())
            assertTrue("$seen", ModelImportState.Copying(0L, 100L) in seen)
            assertEquals(ModelImportState.Idle, seen.last())
        }
    }

    @Test
    fun aFileThatIsNotAModelIsRefusedAfterEightBytes() {
        val documents = listOf(ByteArray(200) { 0x42 } to "a.litertlm", taskBytes(200) to "a.zip", taskBytes(200) to null)
        for ((bytes, name) in documents) {
            val source = Source(bytes)
            assertRefused(ModelImportProblem.NOT_A_MODEL) { ModelDocument(name, 200L, source) }
            assertTrue("read ${source.served} bytes", source.served <= 8)
        }
        assertRefused(ModelImportProblem.NOT_A_MODEL) { ModelDocument("a.litertlm", 5L, Source(liteRtLmBytes().copyOf(5))) }
    }

    @Test
    fun aDocumentThatEndsEarlyIsIncomplete() {
        assertRefused(ModelImportProblem.INCOMPLETE) { ModelDocument("a.litertlm", 200L, Source(liteRtLmBytes(120))) }
    }

    @Test
    fun aDocumentLargerThanItSaysIsCopiedWhole() {
        val bytes = liteRtLmBytes(200)

        assertTrue(import(bytes, size = 100L) is ModelImportOutcome.Imported)

        assertArrayEquals(bytes, library.models.value.candidate!!.descriptor.file.readBytes())
    }

    @Test
    fun aModelThePhoneCannotLoadIsRefused() {
        ramBytes = AiLimits.MEMORY_HEADROOM_BYTES + 100L
        val declared = Source(liteRtLmBytes(101))
        assertRefused(ModelImportProblem.TOO_LARGE) { ModelDocument("a.litertlm", 101L, declared) }
        assertEquals(0, declared.served)
        assertRefused(ModelImportProblem.TOO_LARGE) { ModelDocument("a.litertlm", null, Source(liteRtLmBytes(101))) }

        assertTrue(import(liteRtLmBytes(100)) is ModelImportOutcome.Imported)
    }

    @Test
    fun theMarginCountsAsLackOfSpace() {
        val source = Source(liteRtLmBytes())
        var foldersWhileOpen: Set<String>? = null
        assertRefused(ModelImportProblem.NO_SPACE) {
            foldersWhileOpen = installFolders
            freeBytes = { 100L * MIB }
            ModelDocument("a.litertlm", 80L * MIB, source)
        }
        assertEquals(0, source.served)
        assertEquals(foldersWhileOpen, installFolders)
    }

    @Test
    fun aReadErrorIsNotBlamedOnTheSpace() {
        assertRefused(ModelImportProblem.UNREADABLE) {
            val source = Source(liteRtLmBytes(200), onRead = { served ->
                if (served > 0) {
                    freeBytes = { MIB }
                    throw IOException("the cloud is gone")
                }
            })
            ModelDocument("a.litertlm", 200L, source)
        }
    }

    @Test
    fun aFullDiskWhileWritingIsLackOfSpace() {
        fun failingWith(message: String): () -> ModelDocument = {
            move = { _, _ -> throw IOException(message) }
            ModelDocument("a.litertlm", 200L, Source(liteRtLmBytes(200)))
        }
        assertRefused(ModelImportProblem.NO_SPACE, failingWith(DISK_FULL))
        assertRefused(ModelImportProblem.UNREADABLE, failingWith("something else"))
    }

    @Test
    fun spaceIsWatchedWhenTheSizeIsUnknown() {
        val source = Source(liteRtLmBytes(17 * MIB.toInt()))
        assertRefused(ModelImportProblem.NO_SPACE) {
            freeBytes = { if (source.served == 0) 10L * GIB else 64L * MIB - 1L }
            ModelDocument("a.litertlm", null, source)
        }
        assertTrue("read ${source.served} bytes", source.served <= 16 * MIB + 64 * 1024)
    }

    @Test
    fun aBrokenProviderIsUnreadable() {
        assertRefused(ModelImportProblem.UNREADABLE) { throw SecurityException("revoked") }
        for (at in listOf(0, 8)) {
            assertRefused(ModelImportProblem.UNREADABLE) {
                val source = Source(liteRtLmBytes(200), onRead = { if (it == at) throw IllegalStateException("odd") })
                ModelDocument("a.litertlm", 200L, source)
            }
        }
    }

    @Test
    fun theVisibleNameIsCleanAndNeverAPath() {
        val outcome = import(taskBytes(), name = "../../a\u202Eb\u0000.task") as ModelImportOutcome.Imported

        assertEquals("../../ab.task", library.models.value.candidate?.descriptor?.displayName)
        assertEquals(listOf("ai"), tempFolder.root.list()!!.toList())
        assertEquals(setOf("imported", "models.json"), directory.list()!!.toSet())
        assertEquals(setOf(outcome.installId), installFolders)
        assertEquals(
            setOf("model.task", "model.meta"),
            File(directory, "imported/${outcome.installId}").list()!!.toSet(),
        )

        val letters = "a".repeat(79)
        assertEquals(letters, cleanModelName(letters + "\uD83C\uDFCD", "model.task"))
        assertEquals("a".repeat(80), cleanModelName("a".repeat(200), "model.task"))
        assertEquals("model.task", cleanModelName(null, "model.task"))
        assertEquals("model.task", cleanModelName("  ", "model.task"))
    }

    private companion object {
        const val MIB = 1024L * 1024L
        const val GIB = 1024L * MIB
        const val DISK_FULL = "no space left"
    }
}
