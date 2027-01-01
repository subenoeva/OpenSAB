package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelCatalogEntry
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The real library, importer, engine and coordinator over [directory], with only the edges faked. */
internal class LocalAiHarness(
    val directory: File,
    val settings: SettingsRepository = FakeSettingsRepository(),
) : AutoCloseable {
    /** What the picker gave. */
    var document: () -> ModelDocument = { throw IOException("nothing was picked") }

    /** How `models.json` is replaced. */
    var replace: (File, File) -> Unit = ::replaceAtomically

    var freeBytes: Long = Long.MAX_VALUE / 2
    var availableRamBytes: Long = 4_000_000_000L

    val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    val backend = RecordingAiBackend(directory)
    val official = testModelStore(directory)
    val library = LocalModelLibrary(
        directory = directory,
        official = official,
        openStore = { testModelStore(it) },
        replaceFile = { from, to -> replace(from, to) },
    )
    val engine = LiteRtLocalAiEngine(
        modelStore = library,
        backend = backend,
        memoryReader = { availableRamBytes },
        minAvailableMemoryBytes = 1L,
        idleUnloadMs = 0L,
        maxTokens = LiteRtLocalAiEngine.DEFAULT_MAX_TOKENS,
        cancelGraceMs = 5_000L,
        executor = LiteRtLocalAiEngine.createInferenceExecutor(),
        promptFormatResolver = AiModelCatalog::promptFormatFor,
    )

    /** What the server answers to a download. */
    var respond: (Interceptor.Chain) -> Response = { answer(it, 404, ByteArray(0)) }

    /** Released when a download is cancelled. */
    val downloadCancelled = CountDownLatch(1)

    private val client = OkHttpClient.Builder()
        .addInterceptor { respond(it) }
        .eventListener(object : EventListener() {
            override fun canceled(call: Call) = downloadCancelled.countDown()
        })
        .build()

    /** An official release of [bytes], which the server has unless [respond] changes later. */
    fun publish(bytes: ByteArray = liteRtLmBytes(fill = 0x05)): AiModelCatalogEntry {
        respond = { answer(it, 200, bytes) }
        return AiModelCatalog.ASSIST_MODEL.copy(
            sizeBytes = bytes.size.toLong(),
            sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        )
    }

    private fun answer(chain: Interceptor.Chain, code: Int, body: ByteArray): Response = Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("-")
        .body(body.toResponseBody())
        .build()

    val sabSessions: SabSessions = object : SabSessions {
        override val state = session
    }
    val coordinator = LocalModelCoordinator(
        library = library,
        importer = LocalModelImporter(
            library = library,
            opener = { document() },
            usableSpaceBytes = { freeBytes },
            totalRamBytes = { 8_000_000_000L },
        ),
        downloader = LocalModelDownloader(official, client),
        engine = engine,
        trialRunner = engine,
        sabSessions = sabSessions,
        settingsRepository = settings,
    )

    suspend fun aiEnabled(): Boolean = settings.getSettings().ai.enabled

    suspend fun setAiEnabled(enabled: Boolean) = settings.updateSettings { it.copy(ai = it.ai.copy(enabled = enabled)) }

    fun pick(stream: InputStream, name: String = "mine.litertlm", size: Long? = null) {
        document = { ModelDocument(name, size, stream) }
    }

    fun pick(bytes: ByteArray = liteRtLmBytes(), name: String = "mine.litertlm") =
        pick(ByteArrayInputStream(bytes), name, bytes.size.toLong())

    fun installOfficial(bytes: ByteArray = liteRtLmBytes(fill = 0x01), name: String = "official") = runBlocking {
        assertTrue(official.importFrom(name) { ByteArrayInputStream(bytes) }.isSuccess)
    }

    fun installCandidate(bytes: ByteArray = liteRtLmBytes(), name: String = "mine.litertlm"): String = runBlocking {
        val install = library.createInstall()
        assertTrue(install.store.importFrom(name) { ByteArrayInputStream(bytes) }.isSuccess)
        assertTrue(library.register(install.installId))
        install.installId
    }

    fun installApproved(bytes: ByteArray = liteRtLmBytes(), name: String = "mine.litertlm"): String =
        installCandidate(bytes, name).also { runBlocking { assertTrue(library.approve(it)) } }

    /** How [RecordingAiBackend] calls an imported model. */
    fun nameOf(installId: String): String = "imported/$installId/model.litertlm"

    fun failToSave() {
        replace = { _, _ -> throw IOException("read-only") }
    }

    /** The models that [holds] picks wait for [reply], and the others answer at once. */
    inner class HeldTrial(holds: (path: String) -> Boolean) {
        val asked = CountDownLatch(1)
        val reply = CompletableFuture<String>()

        init {
            backend.onPrompt = { path, _ ->
                if (holds(path)) {
                    asked.countDown()
                    reply
                } else {
                    CompletableFuture.completedFuture("Ok")
                }
            }
            backend.onCancel = { reply.complete("cut short") }
        }
    }

    override fun close() = engine.close()
}

/** Serves its header and then waits, so a copy can be caught half way. Closing it fails the read. */
internal class GatedStream(private val bytes: ByteArray = liteRtLmBytes()) : InputStream() {
    val reading = CountDownLatch(1)
    private val gate = CountDownLatch(1)

    @Volatile
    private var closed = false
    private var served = 0

    fun release() = gate.countDown()

    override fun read(): Int = throw AssertionError("reads come in blocks")

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (served >= 8) {
            reading.countDown()
            gate.await(10, TimeUnit.SECONDS)
            if (closed) throw IOException("closed")
        }
        if (served == bytes.size) return -1
        val count = minOf(len, bytes.size - served)
        bytes.copyInto(b, off, served, served + count)
        served += count
        return count
    }

    override fun close() {
        closed = true
        gate.countDown()
    }
}

internal fun CountDownLatch.reached() = assertTrue("nothing got there in 5 s", await(5, TimeUnit.SECONDS))
