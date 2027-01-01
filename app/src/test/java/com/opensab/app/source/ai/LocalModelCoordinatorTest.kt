package com.opensab.app.source.ai

import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CompletableFuture

class LocalModelCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val opened = mutableListOf<LocalAiHarness>()

    private fun harness() = LocalAiHarness(tempFolder.newFolder()).also { opened += it }

    private val LocalAiHarness.models: LocalModels get() = library.models.value

    private fun <T> CoroutineScope.running(block: suspend () -> T): Deferred<T> = async(Dispatchers.Default) { block() }

    private suspend fun <T> Deferred<T>.soon(): T = withTimeout(5_000) { await() }

    private fun run(block: suspend () -> ModelOperationResult): ModelOperationResult =
        runBlocking { running(block).soon() }

    private val connecting = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU)
    private val connected = SabSessionState.Connected(
        vehicle = KnownVehicle(
            macAddress = MAC,
            displayName = "Bike",
            vehicleInfo = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.TYPE_B, 1, "RH10", DestinationId.EU),
        ),
        session = SecuritySession(MAC, ByteArray(16)),
    )

    @After
    fun tearDown() = opened.forEach { it.close() }

    @Test
    fun importingAModelThatWorksPutsItInUse() {
        val ai = harness()
        ai.pick()
        val seen = Collections.synchronizedList(mutableListOf<ModelOperation?>())
        val observer = CoroutineScope(Dispatchers.Unconfined).launch { ai.coordinator.operation.collect { seen += it } }

        assertEquals(ModelOperationResult.Activated, run { ai.coordinator.importModel("content://picked") })
        observer.cancel()

        assertEquals(ModelSlot.IMPORTED, ai.models.active)
        assertTrue(runBlocking { ai.aiEnabled() })
        assertTrue(ai.coordinator.testStatus.value is AiModelTestStatus.Passed)
        assertEquals(listOf(null, ModelOperation.IMPORTING, ModelOperation.TESTING, null), seen)
    }

    @Test
    fun aFailedTrialKeepsTheApprovedModelInUse() {
        val ai = harness()
        val bytes = liteRtLmBytes(fill = 0x02)
        val a = ai.installApproved(bytes)
        ai.backend.onPrompt = { _, _ -> CompletableFuture.completedFuture("") }
        ai.pick()

        assertEquals(
            ModelOperationResult.NotActivated(ModelTrialResult.Failed),
            run { ai.coordinator.importModel("content://picked") },
        )

        assertEquals(ModelSlot.IMPORTED, ai.models.active)
        assertEquals(a, ai.models.approved?.installId)
        assertArrayEquals(bytes, ai.models.approved!!.descriptor.file.readBytes())
        assertNotNull(ai.models.candidate)
        assertFalse(runBlocking { ai.aiEnabled() })
        assertEquals(AiModelTestStatus.Failed, ai.coordinator.testStatus.value)
    }

    @Test
    fun aBikeThatConnectsWhileTheCandidateAnswersEndsTheTrial() = runBlocking {
        val ai = harness()
        ai.installOfficial()
        val b = ai.installCandidate()
        val held = ai.HeldTrial { "imported" in it }
        val use = running { ai.coordinator.use(ModelSlot.IMPORTED, b) }
        held.asked.reached()

        ai.session.value = connecting

        assertEquals(ModelOperationResult.NotActivated(ModelTrialResult.BikeConnected), use.soon())
        assertEquals("close ${ai.nameOf(b)}", ai.backend.eventLog().last())
        assertEquals(ModelSlot.OFFICIAL, ai.models.active)
        assertEquals(b, ai.models.candidate?.installId)
    }

    @Test
    fun aBikeThatConnectsDuringTheCopyLeavesACandidate() = runBlocking {
        val ai = harness()
        val stream = GatedStream()
        ai.pick(stream)
        val import = running { ai.coordinator.importModel("content://picked") }
        stream.reading.reached()

        ai.session.value = connected
        stream.release()

        assertEquals(ModelOperationResult.NotActivated(ModelTrialResult.BikeConnected), import.soon())
        assertNotNull(ai.models.candidate)
        assertEquals(emptyList<String>(), ai.backend.eventLog())
    }

    @Test
    fun aFailedConnectionDoesNotBlockTheTrial() {
        val ai = harness()
        ai.session.value = SabSessionState.Error(IOException("no bike"))
        ai.pick()

        assertEquals(ModelOperationResult.Activated, run { ai.coordinator.importModel("content://picked") })
    }

    @Test
    fun anApprovedModelThatNoLongerLoadsStaysOutOfUse() {
        val ai = harness()
        ai.installOfficial()
        val a = ai.installApproved()
        runBlocking { assertTrue(ai.library.useOfficial()) }
        ai.backend.onOpen = { if ("imported" in it) throw IOException("damaged") }

        assertEquals(
            ModelOperationResult.NotActivated(ModelTrialResult.Failed),
            run { ai.coordinator.use(ModelSlot.IMPORTED, a) },
        )

        assertEquals(ModelSlot.OFFICIAL, ai.models.active)
        assertEquals(a, ai.models.approved?.installId)
    }

    @Test
    fun usingTheOfficialModelSelectsItBeforeTestingIt() {
        val ai = harness()
        ai.installOfficial()
        ai.installApproved()

        assertEquals(ModelOperationResult.Activated, run { ai.coordinator.use(ModelSlot.OFFICIAL) })
        assertEquals("open model.litertlm", ai.backend.eventLog().first())
        assertTrue(runBlocking { ai.aiEnabled() })

        ai.installApproved()
        ai.backend.onPrompt = { _, _ -> CompletableFuture.completedFuture("") }
        assertEquals(ModelOperationResult.Tested(answered = false), run { ai.coordinator.use(ModelSlot.OFFICIAL) })
        assertEquals(ModelSlot.OFFICIAL, ai.models.active)
        assertFalse(runBlocking { ai.aiEnabled() })
    }

    @Test
    fun aChoiceThatCannotBeSavedTestsNothing() {
        for (enabled in listOf(true, false)) {
            val ai = harness()
            ai.installOfficial()
            ai.installApproved()
            val b = ai.installCandidate()
            runBlocking { ai.setAiEnabled(enabled) }
            val before = ai.models
            ai.failToSave()

            assertEquals(ModelOperationResult.NotSaved, run { ai.coordinator.use(ModelSlot.OFFICIAL) })

            assertEquals(before, ai.models)
            assertEquals(emptyList<String>(), ai.backend.eventLog())
            assertNull(ai.coordinator.testStatus.value)
            assertEquals(enabled, runBlocking { ai.aiEnabled() })

            assertEquals(ModelOperationResult.NotSaved, run { ai.coordinator.use(ModelSlot.IMPORTED, b) })

            assertEquals(before, ai.models)
            assertEquals(enabled, runBlocking { ai.aiEnabled() })
        }
    }

    @Test
    fun usingAnInstallThatWasReplacedDoesNothing() {
        val ai = harness()
        ai.installApproved()

        assertEquals(ModelOperationResult.Gone, run { ai.coordinator.use(ModelSlot.IMPORTED, "old") })
        assertEquals(ModelOperationResult.Gone, run { ai.coordinator.use(ModelSlot.OFFICIAL) })

        assertEquals(emptyList<String>(), ai.backend.eventLog())
    }

    @Test
    fun aSecondOperationIsRefusedWhileOneRuns() = runBlocking {
        val ai = harness()
        ai.installOfficial()
        ai.installApproved()
        val before = ai.models
        val stream = GatedStream()
        ai.pick(stream)
        val import = running { ai.coordinator.importModel("content://picked") }
        stream.reading.reached()

        assertEquals(ModelOperationResult.Busy, ai.coordinator.use(ModelSlot.OFFICIAL))

        assertEquals(before, ai.models)
        assertEquals(ModelOperation.IMPORTING, ai.coordinator.operation.value)
        stream.release()
        assertEquals(ModelOperationResult.Activated, import.soon())
    }

    @Test
    fun leavingDuringTheTrialFreesTheCoordinator() = runBlocking {
        val ai = harness()
        ai.installOfficial()
        ai.pick()
        val held = ai.HeldTrial { "imported" in it }
        val import = running { ai.coordinator.importModel("content://picked") }
        held.asked.reached()

        import.cancel()
        withTimeout(5_000) { import.join() }

        assertNotNull(ai.models.candidate)
        assertNull(ai.coordinator.operation.value)
        assertNull(ai.coordinator.testStatus.value)
        assertNotEquals(ModelOperationResult.Busy, ai.coordinator.use(ModelSlot.OFFICIAL))
    }

    @Test
    fun cancelReachesACopyButNotATrial() = runBlocking {
        val ai = harness()
        val stream = GatedStream()
        ai.pick(stream)
        val cancelled = running { ai.coordinator.importModel("content://picked") }
        stream.reading.reached()
        ai.coordinator.cancel()
        assertEquals(ModelOperationResult.Cancelled, cancelled.soon())

        ai.pick()
        val held = ai.HeldTrial { "imported" in it }
        val import = running { ai.coordinator.importModel("content://picked") }
        held.asked.reached()
        ai.coordinator.cancel()
        assertEquals(ModelOperation.TESTING, ai.coordinator.operation.value)
        held.reply.complete("Ok")
        assertEquals(ModelOperationResult.Activated, import.soon())
    }

    private companion object {
        const val MAC = "02:00:00:00:00:01"
    }
}
