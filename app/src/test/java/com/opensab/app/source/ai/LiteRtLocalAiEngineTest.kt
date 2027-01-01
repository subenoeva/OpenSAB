package com.opensab.app.source.ai

import com.opensab.domain.ai.AiLimits
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.PromptFormat
import com.opensab.domain.ai.RideAiInput
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LiteRtLocalAiEngineTest {

    private lateinit var rootDir: File
    private lateinit var store: LocalModelStore

    private val openEngines = mutableListOf<LiteRtLocalAiEngine>()

    private fun createEngine(
        backend: LocalAiBackend,
        memoryBytes: Long = 4_000_000_000L,
        minAvailableMemoryBytes: Long = 1_500L * 1024L * 1024L,
        idleUnloadMs: Long = 0L,
        cancelGraceMs: Long = 100L,
        promptFormatResolver: (String?) -> PromptFormat = AiModelCatalog::promptFormatFor,
        modelStore: ActiveModelSource = store,
        trialTimeoutMs: Long = 10_000L,
    ): LiteRtLocalAiEngine = LiteRtLocalAiEngine(
        modelStore = modelStore,
        backend = backend,
        memoryReader = { memoryBytes },
        minAvailableMemoryBytes = minAvailableMemoryBytes,
        idleUnloadMs = idleUnloadMs,
        maxTokens = LiteRtLocalAiEngine.DEFAULT_MAX_TOKENS,
        cancelGraceMs = cancelGraceMs,
        executor = LiteRtLocalAiEngine.createInferenceExecutor(),
        promptFormatResolver = promptFormatResolver,
        trialTimeoutMs = trialTimeoutMs,
    ).also { openEngines += it }

    /**
     * Runs [block] outside `runBlocking`'s job tree so a wedged engine fails the test instead of
     * hanging it: a coroutine stuck in `NonCancellable` cannot be cancelled by `withTimeout`.
     */
    private fun <T> completesWithin(millis: Long, block: suspend () -> T): T {
        val future = CompletableFuture<T>()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                future.complete(block())
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
        return try {
            future.get(millis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw AssertionError("Engine call did not complete within ${millis}ms: the engine is wedged")
        }
    }

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("opensab-litert-test").toFile()
        store = LocalModelStore(rootDir, minValidBytes = 16L)
    }

    @After
    fun tearDown() {
        openEngines.forEach { it.close() }
        openEngines.clear()
        rootDir.deleteRecursively()
    }

    private fun installFakeModel(name: String = "gemma-test.task") = runBlocking {
        val payload = ByteArray(32) { 7 }.apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        store.importFrom(name) { ByteArrayInputStream(payload) }
    }

    @Test
    fun returnsNullAndNotInstalledWhenNoModelFileExists() = runBlocking {
        val backend = FakeBackend()
        val engine = createEngine(backend = backend)

        val summary = engine.summarizeMessage("Ana", "Body")

        assertNull(summary)
        assertEquals(0, backend.openCount.get())
        assertEquals(AiModelState.NotInstalled, engine.modelState.value)

        // Installing a model afterwards updates engine.modelState immediately without restart.
        installFakeModel()
        assertTrue(engine.modelState.value is AiModelState.Installed)
    }

    @Test
    fun emitsLowMemoryAndNeverOpensBackendWhenAvailableRamBelowThreshold() = runBlocking {
        installFakeModel()
        val backend = FakeBackend()
        val engine = createEngine(
            backend = backend,
            memoryBytes = 512L * 1024L * 1024L,
            minAvailableMemoryBytes = 1_500L * 1024L * 1024L,
        )

        val result = engine.summarizeMessage("Ana", "Long message")

        assertNull(result)
        assertEquals(0, backend.openCount.get())
        assertEquals(AiModelState.LowMemory, engine.modelState.value)
    }

    @Test
    fun emitsUnsupportedDeviceOnUnsatisfiedLinkErrorAndNeverRetries() = runBlocking {
        installFakeModel()
        val backend = FakeBackend(openError = UnsatisfiedLinkError("libllm_inference.so missing"))
        val engine = createEngine(backend = backend)

        assertNull(engine.summarizeMessage("Ana", "Body 1"))
        assertEquals(AiModelState.UnsupportedDevice, engine.modelState.value)
        assertEquals(1, backend.openCount.get())

        assertNull(engine.summarizeMessage("Ana", "Body 2"))
        assertEquals(1, backend.openCount.get())
    }

    @Test
    fun summarizeMessageSuggestQuickRepliesAndSummarizeRideDelegateAndParse() = runBlocking {
        installFakeModel()
        val responses = ArrayDeque(
            listOf(
                """{"summary":"Ana asks if you arrive before 8pm."}""",
                """{"replies":["On my way","See you at 8","Call you later"]}""",
                """{"title":"Coastal morning loop","note":"Smooth 42 km ride with light curves."}""",
            )
        )
        val backend = FakeBackend(responseProvider = { responses.removeFirst() })
        val engine = createEngine(backend = backend, idleUnloadMs = 0L)

        val summary = engine.summarizeMessage("Ana", "Hey! Are you going to make it to dinner before 8pm tonight or should we wait for you at the restaurant?")
        assertEquals("Ana asks if you arrive before 8pm.", summary)
        assertTrue(engine.modelState.value is AiModelState.Ready)
        assertEquals(1, backend.openCount.get())

        val replies = engine.suggestQuickReplies("Ana", "Are you coming?")
        assertEquals(listOf("On my way", "See you at 8", "Call you later"), replies)
        assertEquals(1, backend.openCount.get())

        val rideSummary = engine.summarizeRide(
            RideAiInput(
                distanceValue = 42.0,
                distanceUnitLabel = "km",
                movingMinutes = 50,
                averageSpeedValue = 50,
                maxSpeedValue = 95,
                speedUnitLabel = "km/h",
                climbMeters = 320,
                descentMeters = 310,
                maxAltitudeMeters = 410,
                curveCount = 45,
                curvinessPerUnit = 180,
                maxLeanLeftDegrees = 28,
                maxLeanRightDegrees = 31,
                stopCount = 1,
                vehicleName = "Forza 750",
                timeOfDay = RideAiInput.TimeOfDay.MORNING,
            ),
            languageTag = "en",
        )
        assertNotNull(rideSummary)
        assertEquals("Coastal morning loop", rideSummary!!.title)
        assertEquals("Smooth 42 km ride with light curves.", rideSummary.note)
        assertEquals(1, backend.openCount.get())

        engine.requestUnload()
    }

    @Test
    fun requestUnloadDuringActiveInferenceCancelsSessionAndClosesOnlyAfterCompletion() = runBlocking {
        installFakeModel()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelCalls = AtomicInteger(0)
        val sessionClosed = CountDownLatch(1)
        val modelClosed = CountDownLatch(1)
        val closedBeforeSessionFinished = AtomicInteger(0)

        val backend = object : LocalAiBackend {
            override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel {
                return object : LoadedLocalAiModel {
                    override fun createSession(temperature: Float, topK: Int): LocalAiSession {
                        return object : LocalAiSession {
                            override fun generateAsync(prompt: String): CompletableFuture<String> {
                                started.countDown()
                                return CompletableFuture.supplyAsync {
                                    release.await(5, TimeUnit.SECONDS)
                                    "Short reply."
                                }
                            }

                            override fun cancel() {
                                cancelCalls.incrementAndGet()
                            }

                            override fun close() {
                                sessionClosed.countDown()
                            }
                        }
                    }

                    override fun close() {
                        if (sessionClosed.count > 0) {
                            closedBeforeSessionFinished.incrementAndGet()
                        }
                        modelClosed.countDown()
                    }
                }
            }
        }

        val engine = createEngine(backend = backend, idleUnloadMs = 0L)

        val deferred = async(Dispatchers.Default) { engine.summarizeMessage("Ana", "Body") }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        engine.requestUnload()
        // Wait briefly for executor to invoke cancel on the active session.
        val cancelDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (cancelCalls.get() == 0 && System.nanoTime() < cancelDeadline) {
            Thread.sleep(5)
        }
        assertEquals(1, cancelCalls.get())
        assertEquals(1L, modelClosed.count)

        release.countDown()
        deferred.await()

        assertTrue(modelClosed.await(5, TimeUnit.SECONDS))
        assertEquals(0, closedBeforeSessionFinished.get())
    }

    @Test
    fun cancellingFirstPromptNeverAllowsTwoConcurrentNativeSessions() = runBlocking {
        installFakeModel()
        val firstStarted = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val activeSessions = AtomicInteger(0)
        val maxConcurrentSessions = AtomicInteger(0)

        val backend = object : LocalAiBackend {
            override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel {
                return object : LoadedLocalAiModel {
                    override fun createSession(temperature: Float, topK: Int): LocalAiSession {
                        val concurrent = activeSessions.incrementAndGet()
                        maxConcurrentSessions.accumulateAndGet(concurrent, ::maxOf)
                        val isFirst = firstStarted.count > 0
                        return object : LocalAiSession {
                            override fun generateAsync(prompt: String): CompletableFuture<String> {
                                if (isFirst) {
                                    firstStarted.countDown()
                                    return CompletableFuture.supplyAsync {
                                        firstRelease.await(5, TimeUnit.SECONDS)
                                        """{"replies":["A","B"]}"""
                                    }
                                }
                                return CompletableFuture.completedFuture("""{"replies":["On my way","Call later"]}""")
                            }

                            override fun cancel() = Unit
                            override fun close() {
                                activeSessions.decrementAndGet()
                            }
                        }
                    }

                    override fun close() = Unit
                }
            }
        }

        val engine = createEngine(backend = backend, idleUnloadMs = 0L)
        val first = async(Dispatchers.Default) { engine.suggestQuickReplies("Ana", "First") }
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

        // Cancel the first coroutine while native generation is still running, then launch a second prompt.
        first.cancel()
        val second = async(Dispatchers.Default) { engine.suggestQuickReplies("Ana", "Second") }
        Thread.sleep(50)
        assertEquals("Second prompt must wait for first native session to finish", 1, maxConcurrentSessions.get())

        firstRelease.countDown()
        assertEquals(listOf("On my way", "Call later"), second.await())
        assertEquals(1, maxConcurrentSessions.get())
    }

    @Test
    fun replacingModelFileReloadsNewWeightsViaGeneration() = runBlocking {
        installFakeModel("model-v1.task")
        val backend = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engine = createEngine(backend = backend, idleUnloadMs = 0L)

        assertEquals(listOf("Yes", "No"), engine.suggestQuickReplies("Ana", "Hi"))
        assertEquals(1, backend.openCount.get())

        installFakeModel("model-v2.task")
        assertEquals(listOf("Yes", "No"), engine.suggestQuickReplies("Ana", "Hi again"))
        assertEquals("Replacing model.task must reload new weights", 2, backend.openCount.get())
    }

    @Test
    fun idleTimeoutUnloadsModelAutomatically() = runBlocking {
        installFakeModel()
        val modelClosed = CountDownLatch(1)
        val backend = FakeBackend(
            responseProvider = { """{"summary":"Summary."}""" },
            onModelClosed = { modelClosed.countDown() },
        )
        val engine = createEngine(backend = backend, idleUnloadMs = 80L)

        assertEquals("Summary.", engine.summarizeMessage("Ana", "This is a much longer incoming chat message that should definitely be summarized."))
        assertTrue("Model should unload after idle timeout", modelClosed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun neverLogsSenderBodyPromptOrModelOutput() = runBlocking {
        installFakeModel()
        val captured = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sink = LogSink { _, _, message, args ->
            captured += listOfNotNull(message, *args.map { it?.toString() }.toTypedArray()).joinToString(" ")
        }
        Log.install(sink)
        try {
            val secretSender = "SECRET_SENDER_42"
            val secretBody = "SECRET_BODY_PAYLOAD_99 " + "padding ".repeat(20)
            val secretOutput = "SECRET_MODEL_OUTPUT_77"
            val backend = FakeBackend(
                responseProvider = { """{"summary":"$secretOutput"}""" },
            )
            val engine = createEngine(backend = backend, idleUnloadMs = 0L)

            assertEquals(secretOutput, engine.summarizeMessage(secretSender, secretBody))
            engine.requestUnload()

            val allLogs = captured.joinToString("\n")
            assertFalse("Sender leaked into logs", allLogs.contains(secretSender))
            assertFalse("Message body leaked into logs", allLogs.contains(secretBody))
            assertFalse("Model output leaked into logs", allLogs.contains(secretOutput))
        } finally {
            Log.uninstall(sink)
        }
    }

    @Test
    fun errorThrownWhileLoadingModelNeverWedgesTheEngine() {
        installFakeModel()
        val backend = FakeBackend(openError = OutOfMemoryError("simulated native allocation failure"))
        val engine = createEngine(backend = backend)

        assertNull(completesWithin(3_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertNull(completesWithin(3_000) { engine.suggestQuickReplies("Ana", "Hi again") })
        assertTrue(engine.modelState.value is AiModelState.Error)
    }

    @Test
    fun errorThrownByNativeGenerationReleasesTheEngineForTheNextPrompt() {
        installFakeModel()
        val calls = AtomicInteger(0)
        val backend = object : LocalAiBackend {
            override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel = object : LoadedLocalAiModel {
                override fun createSession(temperature: Float, topK: Int): LocalAiSession = object : LocalAiSession {
                    override fun generateAsync(prompt: String): CompletableFuture<String> {
                        if (calls.incrementAndGet() == 1) throw OutOfMemoryError("simulated")
                        return CompletableFuture.completedFuture("""{"replies":["Yes","No"]}""")
                    }

                    override fun cancel() = Unit
                    override fun close() = Unit
                }

                override fun close() = Unit
            }
        }
        val engine = createEngine(backend = backend)

        assertNull(completesWithin(3_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertEquals(listOf("Yes", "No"), completesWithin(3_000) { engine.suggestQuickReplies("Ana", "Hi again") })
    }

    @Test
    fun nativeSessionThatIgnoresCancelIsAbandonedWithoutClosingTheModelUnderIt() {
        installFakeModel()
        val stuck = CompletableFuture<String>()
        val sessionsCreated = AtomicInteger(0)
        val modelClosedWhileStuck = AtomicInteger(0)
        val backend = object : LocalAiBackend {
            override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel = object : LoadedLocalAiModel {
                override fun createSession(temperature: Float, topK: Int): LocalAiSession {
                    val isFirst = sessionsCreated.incrementAndGet() == 1
                    return object : LocalAiSession {
                        override fun generateAsync(prompt: String): CompletableFuture<String> =
                            if (isFirst) stuck else CompletableFuture.completedFuture("""{"replies":["Yes","No"]}""")

                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }

                override fun close() {
                    if (!stuck.isDone) modelClosedWhileStuck.incrementAndGet()
                }
            }
        }
        val engine = createEngine(backend = backend, cancelGraceMs = 100L)

        // Quick-reply timeout cancels the session, which never stops: the watchdog must free the caller.
        assertNull(completesWithin(5_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertTrue(engine.modelState.value is AiModelState.Error)

        // While the abandoned session may still be running natively, nothing new starts and nothing closes.
        assertNull(completesWithin(2_000) { engine.suggestQuickReplies("Ana", "Hi again") })
        engine.requestUnload()
        assertEquals(1, sessionsCreated.get())

        // Once native finally returns, the engine recovers and the deferred unload happens safely.
        stuck.complete("""{"replies":["Late","Reply"]}""")
        assertEquals(listOf("Yes", "No"), completesWithin(3_000) { engine.suggestQuickReplies("Ana", "Third") })
        assertEquals(2, sessionsCreated.get())
        assertEquals(0, modelClosedWhileStuck.get())
    }

    @Test
    fun picksPromptFormatFromInstalledModelAndSwitchesOnReplacement() = runBlocking {
        val staged = store.createStagingFile()
        staged.writeBytes(
            ByteArray(32) { 7 }.apply {
                this[0] = 0x50
                this[1] = 0x4B
                this[2] = 0x03
                this[3] = 0x04
            }
        )
        assertTrue(store.promoteStagedFile(staged, "OpenSAB Assist", catalogId = "opensab-assist-v1").isSuccess)

        val backend = FakeBackend(responseProvider = { """{"replies":["Voy","Ok"]}""" })
        val engine = createEngine(
            backend = backend,
            promptFormatResolver = { id ->
                if (id == "opensab-assist-v1") PromptFormat.ASSIST_V1 else PromptFormat.GENERIC_V1
            },
        )

        assertEquals(listOf("Voy", "Ok"), engine.suggestQuickReplies("Marta", "Llegas?"))
        assertTrue("Expected ASSIST_V1 prompt", backend.receivedPrompts.last().startsWith("<task>replies</task>"))

        // Replace with SAF-imported model (catalogId = null): next request must switch back to GENERIC_V1.
        installFakeModel("saf-imported.task")
        assertEquals(listOf("Voy", "Ok"), engine.suggestQuickReplies("Marta", "Llegas?"))
        assertFalse("Expected GENERIC_V1 prompt after SAF replacement", backend.receivedPrompts.last().startsWith("<task>"))
    }

    @Test
    fun ramFloorAllowsAssistModelAt950MiBFreeWhileLargeModelStillRequiresSizePlusHeadroom() = runBlocking {
        val mib = 1024L * 1024L
        fun writeSizedModel(sizeBytes: Long) {
            val modelFile = File(rootDir, LocalModelStore.MODEL_LITERTLM_FILE_NAME)
            java.io.RandomAccessFile(modelFile, "rw").use { raf ->
                raf.setLength(sizeBytes)
                raf.seek(0)
                raf.write("LITERTLM".toByteArray(Charsets.US_ASCII))
            }
            store.refresh()
        }

        // 486 MiB Assist model needs 486 + 384 = 870 MiB (above the 512 MiB floor).
        writeSizedModel(486L * mib)
        val backendLow = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engineLow = createEngine(
            backend = backendLow,
            memoryBytes = 800L * mib,
            minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        )
        assertNull(engineLow.suggestQuickReplies("Ana", "Hi"))
        assertEquals(AiModelState.LowMemory, engineLow.modelState.value)

        val backendOk = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engineOk = createEngine(
            backend = backendOk,
            memoryBytes = 950L * mib,
            minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        )
        assertEquals(listOf("Yes", "No"), engineOk.suggestQuickReplies("Ana", "Hi"))
        assertEquals(1, backendOk.openCount.get())

        // 270 MiB INT4 Assist model needs 270 + 384 = 654 MiB: it must load at the ~720 MiB the
        // Pixel 7 reports available with the ride map open.
        writeSizedModel(270L * mib)
        val backendInt4 = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engineInt4 = createEngine(
            backend = backendInt4,
            memoryBytes = 700L * mib,
            minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        )
        assertEquals(listOf("Yes", "No"), engineInt4.suggestQuickReplies("Ana", "Hi"))
        assertEquals(1, backendInt4.openCount.get())

        // 1600 MiB model still needs 1600 + 384 = 1984 MiB.
        writeSizedModel(1_600L * mib)
        val backendLargeLow = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engineLargeLow = createEngine(
            backend = backendLargeLow,
            memoryBytes = 1_900L * mib,
            minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        )
        assertNull(engineLargeLow.suggestQuickReplies("Ana", "Hi"))
        assertEquals(AiModelState.LowMemory, engineLargeLow.modelState.value)

        val backendLargeOk = FakeBackend(responseProvider = { """{"replies":["Yes","No"]}""" })
        val engineLargeOk = createEngine(
            backend = backendLargeOk,
            memoryBytes = 2_700L * mib,
            minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        )
        assertEquals(listOf("Yes", "No"), engineLargeOk.suggestQuickReplies("Ana", "Hi"))
        assertEquals(1, backendLargeOk.openCount.get())
    }

    private val official = File("official.litertlm")

    @Test
    fun aModelThatVanishesIsClosedAndTheOfficialOneOpened() {
        val source = FakeActiveModelSource().apply { use(File("imported.litertlm"), generation = 1L) }
        val backend = RecordingAiBackend()
        val engine = createEngine(backend, modelStore = source)
        completesWithin(5_000) { engine.healthCheck() }

        source.use(official, generation = 2L)
        completesWithin(5_000) { engine.healthCheck() }

        assertEquals(
            listOf(
                "open imported.litertlm", "prompt imported.litertlm", "close imported.litertlm",
                "open official.litertlm", "prompt official.litertlm",
            ),
            backend.eventLog(),
        )
    }

    @Test
    fun thePromptFormatIsThatOfTheModelThatAnswers() {
        val source = FakeActiveModelSource().apply { use(official, generation = 1L, catalogId = "assist") }
        val prompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val backend = RecordingAiBackend().apply {
            onOpen = { source.use(official, generation = 1L, catalogId = "other") }
            onPrompt = { _, prompt ->
                prompts += prompt
                CompletableFuture.completedFuture("""{"replies":["Yes","No"]}""")
            }
        }
        val engine = createEngine(
            backend,
            modelStore = source,
            promptFormatResolver = { id -> if (id == "assist") PromptFormat.ASSIST_V1 else PromptFormat.GENERIC_V1 },
        )

        assertEquals(listOf("Yes", "No"), completesWithin(5_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertTrue(prompts.single().startsWith("<task>"))
    }

    private val candidate = ActiveModelDescriptor(File("candidate.litertlm"), "candidate", 64L, generation = 0L)
    private val candidateEvents = listOf(
        "open candidate.litertlm", "prompt candidate.litertlm", "close candidate.litertlm",
    )

    private fun officialInUse() = FakeActiveModelSource().apply { use(official, generation = 1L) }

    /** Runs up to its first wait before returning, so what it asks for is already in the queue. */
    private fun <T> CoroutineScope.queued(block: suspend () -> T): Deferred<T> =
        async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { block() }

    private suspend fun <T> Deferred<T>.soon(): T = withTimeout(5_000) { await() }

    private fun CountDownLatch.reached() = assertTrue("nothing got there in 5 s", await(5, TimeUnit.SECONDS))

    /** Answers at once, except for the model called [name], which says when it was asked and waits. */
    private class HeldReply(backend: RecordingAiBackend, name: String) {
        val asked = CountDownLatch(1)
        val reply = CompletableFuture<String>()

        init {
            backend.onPrompt = { path, _ ->
                if (File(path).name == name) {
                    asked.countDown()
                    reply
                } else {
                    CompletableFuture.completedFuture("""{"replies":["Yes","No"]}""")
                }
            }
        }
    }

    @Test
    fun aModelThatAnswersPassesItsTrialAndIsClosed() {
        val backend = RecordingAiBackend()
        val engine = createEngine(backend, modelStore = officialInUse())
        val states = java.util.Collections.synchronizedList(mutableListOf<AiModelState>())
        val observer = CoroutineScope(Dispatchers.Unconfined).launch { engine.modelState.collect { states += it } }

        val result = completesWithin(5_000) { engine.tryModel(candidate) { true } }
        observer.cancel()

        assertTrue("$result", result is ModelTrialResult.Passed && result.latencyMs >= 1L)
        assertEquals(candidateEvents, backend.eventLog())
        assertEquals(listOf(AiModelState.Installed("official.litertlm", 0L)), states)
    }

    @Test
    fun aPromptQueuedDuringATrialIsAnsweredByTheModelInUse() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        val engine = createEngine(backend, modelStore = officialInUse())
        val trial = queued { engine.tryModel(candidate) { true } }
        held.asked.reached()

        val replies = queued { engine.suggestQuickReplies("Ana", "Hi") }
        held.reply.complete("Ok")

        assertTrue(trial.soon() is ModelTrialResult.Passed)
        assertEquals(listOf("Yes", "No"), replies.soon())
        assertEquals(
            candidateEvents + listOf("open official.litertlm", "prompt official.litertlm"),
            backend.eventLog(),
        )
    }

    @Test
    fun aPreloadDuringATrialWaitsAndLoadsTheModelInUse() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        val engine = createEngine(backend, modelStore = officialInUse())
        val trial = queued { engine.tryModel(candidate) { true } }
        held.asked.reached()

        engine.requestPreload()
        held.reply.complete("Ok")

        assertTrue(trial.soon() is ModelTrialResult.Passed)
        assertEquals(candidateEvents + "open official.litertlm", backend.eventLog())
    }

    @Test
    fun aBikeThatConnectsBeforeTheOpenStopsTheTrial() {
        val backend = RecordingAiBackend()
        val engine = createEngine(backend, modelStore = officialInUse())

        assertEquals(ModelTrialResult.BikeConnected, completesWithin(5_000) { engine.tryModel(candidate) { false } })
        engine.setSessionActive(true)
        assertEquals(ModelTrialResult.BikeConnected, completesWithin(5_000) { engine.tryModel(candidate) { true } })

        assertEquals(emptyList<String>(), backend.eventLog())
    }

    @Test
    fun theBikeIsCheckedAfterWaitingForTheEngine() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "official.litertlm")
        val engine = createEngine(backend, modelStore = officialInUse())
        val inference = queued { engine.healthCheck() }
        held.asked.reached()
        val disconnected = AtomicBoolean(true)

        val trial = queued { engine.tryModel(candidate) { disconnected.get() } }
        disconnected.set(false)
        held.reply.complete("Ok")

        assertNotNull(inference.soon())
        assertEquals(ModelTrialResult.BikeConnected, trial.soon())
        assertEquals(listOf("open official.litertlm", "prompt official.litertlm"), backend.eventLog())
    }

    @Test
    fun aTrialSaysWhyItDidNotPass() {
        fun trialOn(backend: RecordingAiBackend, memoryBytes: Long = 4_000_000_000L): Pair<ModelTrialResult, AiModelState> {
            val engine = createEngine(backend, memoryBytes = memoryBytes, modelStore = officialInUse())
            return completesWithin(5_000) { engine.tryModel(candidate) { true } } to engine.modelState.value
        }
        val installed = AiModelState.Installed("official.litertlm", 0L)

        val tight = RecordingAiBackend()
        assertEquals(ModelTrialResult.LowMemory to installed, trialOn(tight, memoryBytes = 1_000L))
        assertEquals(emptyList<String>(), tight.eventLog())

        val broken = RecordingAiBackend().apply { onOpen = { throw java.io.IOException("damaged") } }
        assertEquals(ModelTrialResult.Failed to installed, trialOn(broken))

        val blank = RecordingAiBackend().apply { onPrompt = { _, _ -> CompletableFuture.completedFuture("  ") } }
        assertEquals(ModelTrialResult.Failed to installed, trialOn(blank))
        assertEquals(candidateEvents, blank.eventLog())

        val unsupported = RecordingAiBackend().apply { onOpen = { throw UnsatisfiedLinkError("no library") } }
        assertEquals(ModelTrialResult.UnsupportedDevice to AiModelState.UnsupportedDevice, trialOn(unsupported))
    }

    @Test
    fun theLoadedModelIsClosedBeforeTheCandidateOpens() {
        val backend = RecordingAiBackend()
        val engine = createEngine(backend, modelStore = officialInUse())
        completesWithin(5_000) { engine.healthCheck() }

        assertTrue(completesWithin(5_000) { engine.tryModel(candidate) { true } } is ModelTrialResult.Passed)

        assertEquals(
            listOf("open official.litertlm", "prompt official.litertlm", "close official.litertlm") + candidateEvents,
            backend.eventLog(),
        )
    }

    private fun RecordingAiBackend.answersCancelWith(held: HeldReply) {
        onCancel = { held.reply.complete("cut short") }
    }

    private val officialAnswers = listOf("open official.litertlm", "prompt official.litertlm")

    @Test
    fun memoryPressureInterruptsATrialAndClosesItOnce() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        backend.answersCancelWith(held)
        val engine = createEngine(backend, modelStore = officialInUse())
        val trial = queued { engine.tryModel(candidate) { true } }
        held.asked.reached()

        engine.requestUnload()

        assertEquals(ModelTrialResult.Interrupted, trial.soon())
        assertEquals(candidateEvents, backend.eventLog())
        assertEquals(listOf("Yes", "No"), completesWithin(5_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertEquals(candidateEvents + officialAnswers, backend.eventLog())
    }

    @Test
    fun aTrialThatIgnoresCancelIsClosedOnlyWhenItReturns() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        val engine = createEngine(backend, cancelGraceMs = 100L, modelStore = officialInUse())
        val states = java.util.Collections.synchronizedList(mutableListOf<AiModelState>())
        val observer = CoroutineScope(Dispatchers.Unconfined).launch { engine.modelState.collect { states += it } }
        val trial = queued { engine.tryModel(candidate) { true } }
        held.asked.reached()

        engine.requestUnload()

        assertEquals(ModelTrialResult.Interrupted, trial.soon())
        assertNull(completesWithin(5_000) { engine.suggestQuickReplies("Ana", "Hi") })
        assertEquals(candidateEvents - "close candidate.litertlm", backend.eventLog())

        held.reply.complete("late")
        assertEquals(listOf("Yes", "No"), completesWithin(5_000) { engine.suggestQuickReplies("Ana", "Hi") })
        observer.cancel()
        assertEquals(candidateEvents + officialAnswers, backend.eventLog())
        assertFalse("$states", states.any { it is AiModelState.Error })
    }

    @Test
    fun aTrialThatTakesTooLongFails() {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        backend.answersCancelWith(held)
        val engine = createEngine(backend, modelStore = officialInUse(), trialTimeoutMs = 100L)

        assertEquals(ModelTrialResult.Failed, completesWithin(5_000) { engine.tryModel(candidate) { true } })
        assertEquals(candidateEvents, backend.eventLog())
    }

    @Test
    fun cancellingTheCallerClosesTheCandidateBeforeReturning() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "candidate.litertlm")
        backend.answersCancelWith(held)
        val engine = createEngine(backend, modelStore = officialInUse())
        val trial = queued { engine.tryModel(candidate) { true } }
        held.asked.reached()

        trial.cancel()
        withTimeout(5_000) { trial.join() }

        assertTrue(trial.isCancelled)
        assertEquals(candidateEvents, backend.eventLog())
    }

    @Test
    fun aTrialDoesNotStartOverAStuckSession() = runBlocking {
        val backend = RecordingAiBackend()
        val held = HeldReply(backend, "official.litertlm")
        val engine = createEngine(backend, cancelGraceMs = 100L, modelStore = officialInUse())
        val inference = queued { engine.healthCheck() }
        held.asked.reached()
        engine.requestUnload()
        assertNull(inference.soon())

        assertEquals(ModelTrialResult.Interrupted, completesWithin(5_000) { engine.tryModel(candidate) { true } })
        assertEquals(officialAnswers, backend.eventLog())
    }

    private class FakeBackend(
        private val openError: Throwable? = null,
        private val responseProvider: () -> String = { "Ok" },
        private val onModelClosed: () -> Unit = {},
    ) : LocalAiBackend {
        val openCount = AtomicInteger(0)
        val receivedPrompts = java.util.Collections.synchronizedList(mutableListOf<String>())

        override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel {
            openCount.incrementAndGet()
            openError?.let { throw it }
            return object : LoadedLocalAiModel {
                override fun createSession(temperature: Float, topK: Int): LocalAiSession {
                    return object : LocalAiSession {
                        override fun generateAsync(prompt: String): CompletableFuture<String> {
                            receivedPrompts += prompt
                            return CompletableFuture.completedFuture(responseProvider())
                        }

                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }

                override fun close() {
                    onModelClosed()
                }
            }
        }
    }
}
