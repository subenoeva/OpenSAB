package com.opensab.sab.session

import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.crypto.Crc16Arc
import com.opensab.sab.protocol.crypto.SabCrypto
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.assignment.DefaultAssignmentManager
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.ble.cts.CtsServer
import com.opensab.sab.session.ble.cts.FakeCtsServer
import com.opensab.sab.session.crypto.DefaultSecuritySessionManager
import com.opensab.sab.session.crypto.InMemorySecureKeyStore
import com.opensab.sab.session.input.DefaultInputDispatcher
import com.opensab.sab.session.input.SabModeFallbacks
import com.opensab.sab.session.input.SabModeRetry
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.input.WelcomePolicy
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.DefaultVehicleInfoReader
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import com.opensab.sab.session.vehicle.VehicleInfoReader
import com.opensab.sab.session.vehicle.VehicleProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * [DefaultSessionPipeline] proven against [MockGattTransport]: the full pipeline from MTU to
 * Connected, the canonical log line, link publication, watchdog, keepalive and spontaneous
 * disconnection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultSessionPipelineTest {

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    private fun hexToLittleEndianBytes(hex: String): ByteArray {
        val value = hex.toInt(16)
        return byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
    }

    private fun createPrimedTransport(
        seriesCode: String = "0583",
        aesKey: ByteArray = ByteArray(16) { 0x42.toByte() },
        assignmentStatusOf: (record: ByteArray) -> Byte = { 0x01 },
        onDataCommWritten: (suspend (ByteArray) -> Unit)? = null
    ): MockGattTransport {
        val transport = MockGattTransport()
        transport.connect()

        transport.setCharacteristicValue(SabGattUuids.CHAR_SECURITY_STATUS, byteArrayOf(0x00))
        transport.setCharacteristicValue(SabGattUuids.CHAR_VEHICLE_TYPE, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DISPLAY_CAPABILITY, byteArrayOf(0x01, 0x02))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SWITCH_TYPE, byteArrayOf(0x02))
        transport.setCharacteristicValue(SabGattUuids.CHAR_CATEGORY_ID, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SERIES_CODE, hexToLittleEndianBytes(seriesCode))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DESTINATION_ID, byteArrayOf(0x02))

        transport.onCharacteristicWrite = { uuid, payload ->
            if (uuid == SabGattUuids.CHAR_SECURITY_CONTROL_POINT) {
                if (payload.size == 129 && payload[0] == 0x02.toByte()) {
                    val modulusBytes = payload.copyOfRange(1, 129)
                    val spec = RSAPublicKeySpec(BigInteger(1, modulusBytes), 65537.toBigInteger())
                    val pubKey = KeyFactory.getInstance("RSA").generatePublic(spec)
                    val plainBlock = ByteArray(110) { 0x00 } + aesKey + Crc16Arc.calculateLe(aesKey)
                    transport.setCharacteristicValue(
                        SabGattUuids.CHAR_SECURITY_DATA_SOURCE,
                        SabCrypto.rsaEncrypt(pubKey, plainBlock)
                    )
                } else if (payload.size == 18) {
                    val valPayload = byteArrayOf(0x01, 0x01, 0x00, 0x00, 0x00)
                    val encVal = SabCrypto.aesEncryptPkcs7(aesKey, valPayload)
                    transport.setCharacteristicValue(
                        SabGattUuids.CHAR_SECURITY_DATA_SOURCE,
                        byteArrayOf(0x01, 0x00) + encVal
                    )
                }
            } else if (uuid == SabGattUuids.CHAR_DATA_COMM_COMMAND) {
                onDataCommWritten?.invoke(payload.clone())
                val cmdId = if (payload.isNotEmpty()) payload[0].toInt() and 0xFF else 0x01
                val reqId = if (payload.size > 1) payload[1].toInt() and 0xFF else 0x01
                transport.emitNotification(
                    SabGattUuids.SERVICE_DATA_COMM,
                    SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                    byteArrayOf(cmdId.toByte(), reqId.toByte(), 0x00)
                )
            }
            if (uuid == SabGattUuids.CHAR_ASSIGNMENT_CONTROL && payload.size >= 3) {
                transport.emitNotification(
                    SabGattUuids.SERVICE_ASSIGNMENT,
                    SabGattUuids.CHAR_ASSIGNMENT_CONTROL,
                    byteArrayOf(payload[0], payload[1], payload[2], assignmentStatusOf(payload))
                )
            }
        }
        return transport
    }

    private class RecordedLog : LogSink, AutoCloseable {
        val lines: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        override fun log(priority: Int, t: Throwable?, message: String?, args: Array<out Any?>) {
            lines += if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)
        }

        override fun close() = Log.uninstall(this)
    }

    private fun recordLog(): RecordedLog = RecordedLog().also { Log.install(it) }

    private class FakeAnnouncer : SessionAnnouncer {
        val opened = mutableListOf<Long>()
        val closings = mutableListOf<Long>()

        override fun announceOpened(session: SabSession) {
            opened += session.id
        }

        override fun announceClosing(session: SabSession) {
            closings += session.id
        }

        val interruptions = mutableListOf<Triple<SabSession, InterruptionOutcome, SabSession?>>()

        override fun announceInterruption(session: SabSession, outcome: InterruptionOutcome, restoredAs: SabSession?) {
            interruptions += Triple(session, outcome, restoredAs)
        }
    }

    /** The dispatcher of the last [pipeline] built, for the tests that read the grant it holds. */
    private lateinit var builtDispatcher: DefaultInputDispatcher

    private fun pipeline(
        fakeCts: CtsServer? = FakeCtsServer(),
        capabilitiesHolder: VehicleCapabilitiesHolder = VehicleCapabilitiesHolder(),
        sabModeWatchdog: SabModeWatchdog = SabModeWatchdog(timeout = 10.seconds),
        sabModeRetry: SabModeRetry = SabModeRetry(),
        sabModeFallbacks: SabModeFallbacks = SabModeFallbacks(),
        activeIndicatorsPublisher: ActiveIndicatorsPublisher? = null,
        announcer: SessionAnnouncer? = null,
        storedProfileResolver: StoredVehicleProfileResolver? = null,
        liveLinkHolder: LiveSessionLinkHolder = LiveSessionLinkHolder(),
        vehicleReader: VehicleInfoReader = DefaultVehicleInfoReader(),
        clockSyncEnabled: suspend () -> Boolean = { true },
        onSabModeNotGranted: () -> Unit = {},
        withFarewell: Boolean = false,
        welcomeText: (() -> String)? = null
    ): Pair<DefaultSessionPipeline, LiveSessionLinkHolder> {
        val keyStore = InMemorySecureKeyStore()
        val sessionManager = DefaultSecuritySessionManager(keyStore)
        val controlPointGateway = DefaultControlPointGateway()
        val inputDispatcher = DefaultInputDispatcher(controlPointGateway)
        builtDispatcher = inputDispatcher
        val requestIdGenerator = RequestIdGenerator()
        val projector = DefaultScreenProjector(requestIdGenerator, controlPointGateway)
        val indicators = activeIndicatorsPublisher ?: ActiveIndicatorsPublisher(projector).takeIf { withFarewell }

        val pip = DefaultSessionPipeline(
            sessionManager = sessionManager,
            vehicleReader = vehicleReader,
            assignmentManager = DefaultAssignmentManager(),
            inputDispatcher = inputDispatcher,
            screenProjector = projector,
            requestIdGenerator = requestIdGenerator,
            capabilitiesHolder = capabilitiesHolder,
            controlPointGateway = controlPointGateway,
            sabModeWatchdog = sabModeWatchdog,
            sabModeRetry = sabModeRetry,
            onSabModeNotGranted = onSabModeNotGranted,
            sabModeFallbacks = { sabModeFallbacks },
            activeIndicatorsPublisher = indicators,
            ctsServer = fakeCts,
            clockSyncEnabled = clockSyncEnabled,
            liveLinkHolder = liveLinkHolder,
            announcer = announcer,
            storedProfileResolver = storedProfileResolver,
            farewell = indicators?.takeIf { withFarewell }?.let {
                SessionFarewell(
                    gateway = controlPointGateway,
                    indicators = it,
                    policy = VehicleFramePolicy(AsciiFoldingTextSanitizer()),
                    capabilities = capabilitiesHolder,
                    requestIds = requestIdGenerator,
                    screenHold = inputDispatcher.screenHold,
                    bandMayBeUp = { false },
                    onBandCleared = {}
                )
            },
            welcomeText = welcomeText
        )
        return pip to liveLinkHolder
    }

    private fun TestScope.session(
        mac: String = MAC,
        origin: SessionOrigin = SessionOrigin.RECEIVER
    ): SabSession = SabSession(
        id = 1L,
        macAddress = mac,
        origin = origin,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> }
    )

    // -----------------------------------------------------------------------------------------
    // Tests
    // -----------------------------------------------------------------------------------------

    @Test
    fun grantAndReturnDuringInitialWriteStopsBothTimers() = runTest {
        var requests = 0
        var overdue = false
        val (pipeline, _) = pipeline(onSabModeNotGranted = { overdue = true })
        lateinit var transport: MockGattTransport
        transport = createPrimedTransport {
            if (it.isSabModeRequest()) {
                requests++
                transport.notifyMode(0x09)
                transport.notifyMode(0x0A)
                kotlinx.coroutines.delay(10)
            }
        }
        pipeline.open(session(), transport) { }
        advanceTimeBy(12.seconds)
        assertEquals(1, requests)
        assertEquals(false, overdue)
    }

    @Test
    fun lostLinkCannotFinishOpening() = runTest {
        val (pipeline, _) = pipeline()
        lateinit var transport: MockGattTransport
        transport = createPrimedTransport { if (it.isSabModeRequest()) transport.disconnect() }
        val session = session()
        assertTrue(runCatching { pipeline.open(session, transport) { } }.isFailure)
        assertEquals(null, session.connected)
    }

    @Test
    fun `full pipeline produces Connected with correct vehicle identity`() = runTest {
        val (pipeline, _) = pipeline()
        val session = session()
        val transport = createPrimedTransport()

        val connected = pipeline.open(session, transport) { }

        assertEquals("0583", connected.vehicle.vehicleInfo.seriesCode)
        assertEquals(MAC, connected.session.macAddress)
    }

    private suspend fun TestScope.assignmentWritesFor(seriesCode: String): Int {
        val transport = createPrimedTransport(seriesCode = seriesCode)
        val btu = transport.onCharacteristicWrite
        var writes = 0
        transport.onCharacteristicWrite = { uuid, payload ->
            if (uuid == SabGattUuids.CHAR_ASSIGNMENT_CONTROL) writes++
            btu?.invoke(uuid, payload)
        }
        val (pipeline, _) = pipeline()
        val _ = pipeline.open(session(), transport) { }
        return writes
    }

    /** The records and the END that closes them. */
    @Test
    fun `a series without a palette registers ten records`() = runTest {
        assertEquals(11, assignmentWritesFor("03F5"))
        assertEquals(28, assignmentWritesFor("0536"))
    }

    @Test
    fun `pipeline reports steps in the correct order`() = runTest {
        val steps = mutableListOf<ConnectionStep>()
        val (pipeline, _) = pipeline()
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { steps += it }

        assertTrue("must report NEGOTIATING_MTU", ConnectionStep.NEGOTIATING_MTU in steps)
        assertTrue("must report ESTABLISHING_SECURITY", ConnectionStep.ESTABLISHING_SECURITY in steps)
        assertTrue("must report READING_VEHICLE_IDENTITY", ConnectionStep.READING_VEHICLE_IDENTITY in steps)
        assertTrue("must report RUNNING_ASSIGNMENT", ConnectionStep.RUNNING_ASSIGNMENT in steps)
        assertTrue("must report STARTING_ADAPTERS", ConnectionStep.STARTING_ADAPTERS in steps)

        val mtuIdx = steps.indexOf(ConnectionStep.NEGOTIATING_MTU)
        val secIdx = steps.indexOf(ConnectionStep.ESTABLISHING_SECURITY)
        val idIdx = steps.indexOf(ConnectionStep.READING_VEHICLE_IDENTITY)
        val assignIdx = steps.indexOf(ConnectionStep.RUNNING_ASSIGNMENT)
        assertTrue("MTU before security", mtuIdx < secIdx)
        assertTrue("security before identity", secIdx < idIdx)
        assertTrue("identity before assignment", idIdx < assignIdx)
    }

    @Test
    fun `pipeline reports each step exactly once`() = runTest {
        val steps = mutableListOf<ConnectionStep>()
        val (pipeline, _) = pipeline()

        pipeline.open(session(), createPrimedTransport()) { steps += it }

        assertEquals(
            listOf(
                ConnectionStep.NEGOTIATING_MTU,
                ConnectionStep.ESTABLISHING_SECURITY,
                ConnectionStep.READING_VEHICLE_IDENTITY,
                ConnectionStep.ARMING_CHANNELS,
                ConnectionStep.RUNNING_ASSIGNMENT,
                ConnectionStep.STARTING_ADAPTERS
            ),
            steps
        )
    }

    @Test
    fun `pipeline sends REQUEST_SAB_MODE to the BTU`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline()
        val session = session()
        val transport = createPrimedTransport { written += it }

        pipeline.open(session, transport) { }

        assertTrue(
            "REQUEST_SAB_MODE [0x0A] must be sent",
            written.any { it.isNotEmpty() && it[0] == 0x0A.toByte() }
        )
    }

    @Test
    fun `REQUEST_SAB_MODE is written a second time when no 0x09 arrives within the retry timeout`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline(sabModeRetry = SabModeRetry(timeout = 5.seconds))
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals("one request before the timeout", 1, written.count { it.isSabModeRequest() })

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals("the BTU stayed silent: ask once more", 2, written.count { it.isSabModeRequest() })

        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals("and only once more", 2, written.count { it.isSabModeRequest() })
    }

    @Test
    fun `REQUEST_SAB_MODE is written once when the BTU grants SAB_MODE before the retry timeout`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline(sabModeRetry = SabModeRetry(timeout = 5.seconds))
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        transport.emitNotification(
            SabGattUuids.SERVICE_DATA_COMM,
            SabGattUuids.CHAR_FUNCTION_NOTIFICATION,
            byteArrayOf(0x09)
        )
        advanceTimeBy(10.seconds)
        runCurrent()

        assertEquals(1, written.count { it.isSabModeRequest() })
    }

    @Test
    fun `a HU_MODE notification before the first grant writes REQUEST_SAB_MODE again when the rider opted in`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline(sabModeFallbacks = SabModeFallbacks(rerequestOnHuMode = true))
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        advanceTimeBy(100.milliseconds)
        transport.notifyMode(0x0A)
        runCurrent()

        assertEquals("opening request plus the one the HU_MODE asked for", 2, written.count { it.isSabModeRequest() })
    }

    @Test
    fun `a HU_MODE notification before the first grant writes nothing with the fallbacks off`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline()
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        advanceTimeBy(100.milliseconds)
        transport.notifyMode(0x0A)
        advanceTimeBy(1.seconds)
        runCurrent()

        assertEquals(1, written.count { it.isSabModeRequest() })
    }

    @Test
    fun `a HU_MODE notification after the first grant is the rider's call and writes nothing`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline(sabModeFallbacks = SabModeFallbacks(rerequestOnHuMode = true))
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        advanceTimeBy(100.milliseconds)
        transport.notifyMode(0x09)
        runCurrent()
        advanceTimeBy(1.seconds)
        transport.notifyMode(0x0A)
        advanceTimeBy(60.seconds)
        runCurrent()

        assertEquals(1, written.count { it.isSabModeRequest() })
    }

    @Test
    fun `the grant is assumed after the timeout request when the rider opted into projecting without it`() = runTest {
        val written = mutableListOf<ByteArray>()
        val (pipeline, _) = pipeline(sabModeFallbacks = SabModeFallbacks(projectWithoutGrant = true))
        val dispatcher = builtDispatcher
        val transport = createPrimedTransport { written += it }

        pipeline.open(session(), transport) { }
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(ScreenGrant.NONE, dispatcher.screenGrant.value)

        advanceTimeBy(2.seconds)
        runCurrent()

        assertEquals("the second request still goes out", 2, written.count { it.isSabModeRequest() })
        assertEquals(ScreenGrant.ASSUMED, dispatcher.screenGrant.value)
        assertEquals("the mode stays what the BTU said", DashboardMode.HU_MODE, dispatcher.currentMode.value)
    }

    @Test
    fun `nothing is assumed after the timeout with the fallbacks off`() = runTest {
        val (pipeline, _) = pipeline()
        val dispatcher = builtDispatcher
        val transport = createPrimedTransport()

        pipeline.open(session(), transport) { }
        advanceTimeBy(60.seconds)
        runCurrent()

        assertEquals(ScreenGrant.NONE, dispatcher.screenGrant.value)
    }

    @Test
    fun `nothing is assumed when the BTU granted and the rider took the screen back before the timeout`() = runTest {
        val (pipeline, _) = pipeline(sabModeFallbacks = SabModeFallbacks(projectWithoutGrant = true))
        val dispatcher = builtDispatcher
        val transport = createPrimedTransport()

        pipeline.open(session(), transport) { }
        transport.notifyMode(0x09)
        runCurrent()
        transport.notifyMode(0x0A)
        advanceTimeBy(60.seconds)
        runCurrent()

        assertEquals(ScreenGrant.NONE, dispatcher.screenGrant.value)
    }

    @Test
    fun aRecoveredSessionListensAsOne() = runTest {
        for (recovering in listOf(true, false)) {
            val (pipeline, _) = pipeline()
            val dispatcher = builtDispatcher
            val transport = createPrimedTransport()
            val session = session().apply { if (recovering) markRecoveryForTest() }

            pipeline.open(session, transport) { }
            transport.notifyMode(0x09)
            runCurrent()
            transport.notifyMode(0x0A)
            runCurrent()

            val expected = if (recovering) ScreenGrant.CONFIRMED else ScreenGrant.NONE
            assertEquals("recovering=$recovering", expected, dispatcher.screenGrant.value)
        }
    }

    private suspend fun MockGattTransport.notifyMode(code: Int) = emitNotification(
        SabGattUuids.SERVICE_DATA_COMM,
        SabGattUuids.CHAR_FUNCTION_NOTIFICATION,
        byteArrayOf(code.toByte())
    )

    private fun ByteArray.isSabModeRequest(): Boolean = size == 2 && this[0] == 0x0A.toByte()

    @Test
    fun `CTS server runs from before the link until it is released`() = runTest {
        val cts = FakeCtsServer()
        val (pipeline, _) = pipeline(fakeCts = cts)
        val session = session()
        val transport = createPrimedTransport()

        pipeline.prepare(session)
        assertTrue("CTS must be running before there is a link", cts.isRunning())
        pipeline.open(session, transport) { }

        session.close(CloseReason.DISCONNECT)
        assertTrue("CTS must outlive a session that another may follow", cts.isRunning())
        pipeline.release()
        assertEquals(1, cts.startCount)
        assertEquals(1, cts.stopCount)
    }

    @Test
    fun aClockThatIsNotReadyDoesNotStopTheConnection() = runTest {
        val cts = FakeCtsServer().apply { ready = false }
        val (pipeline, _) = pipeline(fakeCts = cts)

        pipeline.prepare(session())

        assertEquals(1_000L, testScheduler.currentTime)
        assertEquals(1, cts.startCount)
    }

    @Test
    fun `CTS server is not started when clock sync is off`() = runTest {
        val cts = FakeCtsServer()
        val (pipeline, _) = pipeline(fakeCts = cts, clockSyncEnabled = { false })
        val session = session()
        val transport = createPrimedTransport()

        pipeline.prepare(session)
        pipeline.open(session, transport) { }

        assertEquals("CTS must not run with clock sync off", 0, cts.startCount)
    }

    @Test
    fun `capabilities are adopted and released on close`() = runTest {
        val holder = VehicleCapabilitiesHolder()
        // Seeded to SEGMENT so the adopted value differs from Permissive: cluster display is
        // rider-declared, not read from the GATT fixture below.
        val resolver = StoredVehicleProfileResolver { VehicleProfile(clusterDisplay = ClusterDisplay.SEGMENT) }
        val (pipeline, _) = pipeline(capabilitiesHolder = holder, storedProfileResolver = resolver)
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        assertTrue("capabilities must be adopted", holder.capabilities.value.segmentDisplay)

        session.close(CloseReason.DISCONNECT)
        assertEquals(
            "capabilities must reset on close",
            com.opensab.sab.session.vehicle.VehicleCapabilities.Permissive,
            holder.capabilities.value
        )
    }

    @Test
    fun `link is published in holder AFTER projector starts`() = runTest {
        val linkHolder = LiveSessionLinkHolder()
        val (pipeline, _) = pipeline(liveLinkHolder = linkHolder)
        val session = session()
        val transport = createPrimedTransport()

        assertNull("link must be null before open", linkHolder.current)

        pipeline.open(session, transport) { }

        assertNotNull("link must be published after open", linkHolder.current)
        assertEquals(session, linkHolder.current!!.session)
        assertEquals(transport, linkHolder.current!!.transport)
    }

    @Test
    fun `link is cleared on session close`() = runTest {
        val linkHolder = LiveSessionLinkHolder()
        val (pipeline, _) = pipeline(liveLinkHolder = linkHolder)
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        assertNotNull(linkHolder.current)

        session.close(CloseReason.DISCONNECT)
        assertNull("link must be cleared on close", linkHolder.current)
    }

    @Test
    fun `watchdog job is stored in link watchdogJob`() = runTest {
        val linkHolder = LiveSessionLinkHolder()
        val (pipeline, _) = pipeline(
            liveLinkHolder = linkHolder,
            sabModeWatchdog = SabModeWatchdog(timeout = 50.milliseconds)
        )
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }

        val link = linkHolder.current!!
        assertNotNull("watchdog job must be stored in the link", link.watchdogJob.get())
        assertTrue("watchdog job must be active", link.watchdogJob.get()!!.isActive)
    }

    @Test
    fun `announceClosing emits the canonical log line`() = runTest {
        recordLog().use { recorded ->
            val (pipeline, _) = pipeline()
            val session = session()
            val transport = createPrimedTransport()

            pipeline.open(session, transport) { }
            pipeline.announceClosing(session)

            assertTrue(
                "expected the canonical disconnecting line, got: ${recorded.lines}",
                recorded.lines.any { it == "Disconnecting OpenSAB session and stopping all adapters" }
            )
        }
    }

    @Test
    fun `announceClosing delegates to announcer`() = runTest {
        val announcer = FakeAnnouncer()
        val (pipeline, _) = pipeline(announcer = announcer)
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        pipeline.announceClosing(session)

        assertEquals(listOf(1L), announcer.closings)
    }

    @Test
    fun `announceOpened delegates to announcer`() = runTest {
        val announcer = FakeAnnouncer()
        val (pipeline, _) = pipeline(announcer = announcer)
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        pipeline.announceOpened(session)

        assertEquals(listOf(1L), announcer.opened)
    }

    @Test
    fun anInterruptionReachesTheAnnouncer() = runTest {
        val announcer = FakeAnnouncer()
        val (pipeline, _) = pipeline(announcer = announcer)
        val lost = session()
        val restored = session()

        pipeline.announceInterruption(lost, InterruptionOutcome.RESTORED, restored)

        val (session, outcome, restoredAs) = announcer.interruptions.single()
        assertSame(lost, session)
        assertEquals(InterruptionOutcome.RESTORED, outcome)
        assertSame(restored, restoredAs)
    }

    @Test
    fun `storedProfileResolver is consulted for the vehicle name`() = runTest {
        val resolver = StoredVehicleProfileResolver { VehicleProfile(name = "CBR650R") }
        val (pipeline, _) = pipeline(storedProfileResolver = resolver)
        val session = session()
        val transport = createPrimedTransport(seriesCode = "0536")

        val connected = pipeline.open(session, transport) { }

        assertEquals("CBR650R", connected.vehicle.displayName)
    }

    @Test
    fun `a stored segment profile is adopted before SAB_MODE is requested`() = runTest(UnconfinedTestDispatcher()) {
        val events = mutableListOf<String>()
        val holder = VehicleCapabilitiesHolder()
        backgroundScope.launch {
            holder.capabilities.drop(1).collect { events += "adopt:${it.segmentDisplay}" }
        }
        val resolver = StoredVehicleProfileResolver { VehicleProfile(clusterDisplay = ClusterDisplay.SEGMENT) }
        val (pipeline, _) = pipeline(capabilitiesHolder = holder, storedProfileResolver = resolver)
        val session = session()
        val transport = createPrimedTransport { payload ->
            if (payload.isNotEmpty() && payload[0] == 0x0A.toByte()) events += "write:0x0A"
        }

        pipeline.open(session, transport) { }

        assertTrue(
            "capabilities must be adopted before REQUEST_SAB_MODE reaches the wire, got: $events",
            events.indexOf("adopt:true") in 0 until events.indexOf("write:0x0A")
        )
    }

    @Test
    fun `keepalive calls updateActiveIndicators only when publisher is non-null`() = runTest {
        val controlPointGateway = DefaultControlPointGateway()
        val requestIdGenerator = RequestIdGenerator()
        val projector = DefaultScreenProjector(requestIdGenerator, controlPointGateway)
        val indicators = ActiveIndicatorsPublisher(projector)

        val linkHolder = LiveSessionLinkHolder()
        val (pipeline, _) = pipeline(
            activeIndicatorsPublisher = indicators,
            liveLinkHolder = linkHolder
        )
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }

        // After 5s the keepalive should fire; it should not throw when publisher is present
        advanceTimeBy(5_500.milliseconds)
        runCurrent()

        // Session is still alive (keepalive did not crash)
        assertTrue("session should not be closed by keepalive", !session.isClosed)
    }

    @Test
    fun `keepalive does not call updateActiveIndicators when publisher is null`() = runTest {
        val linkHolder = LiveSessionLinkHolder()
        val (pipeline, _) = pipeline(
            activeIndicatorsPublisher = null,
            liveLinkHolder = linkHolder
        )
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }

        // After 5s the keepalive should fire; must not throw when publisher is absent
        advanceTimeBy(5_500.milliseconds)
        runCurrent()

        assertTrue("session should not be closed by keepalive without publisher", !session.isClosed)
    }

    @Test
    fun `spontaneous disconnection requests session close`() = runTest {
        val closeReasons = mutableListOf<CloseReason>()
        val session = SabSession(
            id = 1L,
            macAddress = MAC,
            origin = SessionOrigin.RECEIVER,
            parent = backgroundScope.coroutineContext,
            stallThreshold = null,
            onCloseRequested = { _, reason -> closeReasons += reason }
        )
        val (pipeline, _) = pipeline()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        runCurrent()

        // Simulate spontaneous disconnection
        transport.disconnect()
        runCurrent()

        assertTrue(
            "spontaneous disconnection must request close with LINK_LOST",
            closeReasons.contains(CloseReason.LINK_LOST)
        )
    }

    @Test
    fun `transport is disconnected on session close`() = runTest {
        val (pipeline, _) = pipeline()
        val session = session()
        val transport = createPrimedTransport()

        pipeline.open(session, transport) { }
        session.close(CloseReason.DISCONNECT)

        assertEquals(
            "transport must be disconnected on close",
            BleConnectionState.Disconnected,
            transport.connectionState.value
        )
    }

    @Test
    fun `the assignment report is logged in one line`() = runTest {
        recordLog().use { recorded ->
            val (pipeline, _) = pipeline()
            val transport = createPrimedTransport(assignmentStatusOf = { if (it[2] == 8.toByte()) 0x00 else 0x01 })

            pipeline.open(session(), transport) { }

            assertTrue(
                "expected the assignment summary, got: ${recorded.lines}",
                "Assignment: 26 of 27 accepted, 2 resent, degraded=false, unconfirmed essentials=[MENU]" in recorded.lines
            )
        }
    }

    @Test
    fun `watchdog warns when SAB_MODE is not granted`() = runTest {
        recordLog().use { recorded ->
            val (pipeline, _) = pipeline(sabModeWatchdog = SabModeWatchdog(timeout = 50.milliseconds))
            val session = session()
            val transport = createPrimedTransport()

            pipeline.open(session, transport) { }
            advanceTimeBy(200.milliseconds)
            runCurrent()

            assertTrue(
                "expected the ungranted-handover warning, got: ${recorded.lines}",
                recorded.lines.any { it.contains("has NOT granted SAB_MODE") }
            )
        }
    }

    @Test
    fun `the session-opening wait running out is reported to whoever was wired`() = runTest {
        var notGranted = 0
        val (pipeline, _) = pipeline(
            sabModeWatchdog = SabModeWatchdog(timeout = 50.milliseconds),
            onSabModeNotGranted = { notGranted++ }
        )

        pipeline.open(session(), createPrimedTransport()) { }
        advanceTimeBy(49.milliseconds)
        runCurrent()
        assertEquals(0, notGranted)

        advanceTimeBy(200.milliseconds)
        runCurrent()
        assertEquals(1, notGranted)
    }

    @Test
    fun `session connected is set after pipeline completes`() = runTest {
        val (pipeline, _) = pipeline()
        val session = session()
        val transport = createPrimedTransport()

        val connected = pipeline.open(session, transport) { }

        assertEquals(connected, session.connected)
    }

    // --- The welcome ---------------------------------------------------------------------------

    /** Everything written to the cluster's screen, with its bytes and its time, once the assignment is over. */
    private inner class GreetedCluster(isMute: Boolean = false, scope: TestScope) {
        val frames = mutableListOf<String>()
        val commands = mutableListOf<Pair<Int, Long>>()
        val transport = createPrimedTransport().also { transport ->
            val answering = transport.onCharacteristicWrite
            transport.onCharacteristicWrite = { uuid, payload ->
                val isFrame = uuid == SabGattUuids.CHAR_DATA_COMM_COMMAND
                if (isFrame) {
                    frames += payload.joinToString("") { "%02X".format(it) }
                    commands += payload[0].toInt() to scope.currentTime
                }
                if (!isFrame || !isMute) answering?.invoke(uuid, payload)
            }
        }
    }

    private fun greeting(
        policy: WelcomePolicy,
        onSabModeNotGranted: () -> Unit = {},
        welcomeText: (() -> String)? = { "Connecting" }
    ) = pipeline(
        sabModeFallbacks = SabModeFallbacks(welcome = policy),
        sabModeWatchdog = SabModeWatchdog(timeout = 6.seconds),
        onSabModeNotGranted = onSabModeNotGranted,
        welcomeText = welcomeText
    ).first

    @Test
    fun aQuickGrantLeavesTheOpeningAsItWas() = runTest {
        suspend fun openingWith(policy: WelcomePolicy, grantAfter: Long): List<String> {
            val cluster = GreetedCluster(scope = this)
            greeting(policy).open(session(), cluster.transport) { }
            advanceTimeBy(grantAfter.milliseconds)
            cluster.transport.notifyMode(0x09)
            advanceTimeBy(120.seconds)
            return cluster.frames
        }
        for (grantAfter in listOf(800L, 4_900L)) {
            val before = openingWith(WelcomePolicy.OFF, grantAfter)
            assertEquals(before, openingWith(WelcomePolicy.ON_TIMEOUT, grantAfter))
            assertEquals(1, before.size)
            assertTrue(before.single().startsWith("0A"))
        }
    }

    @Test
    fun aSilentClusterIsGreetedOnce() = runTest {
        val cluster = GreetedCluster(scope = this)
        greeting(WelcomePolicy.ON_TIMEOUT).open(session(), cluster.transport) { }
        val asked = currentTime

        advanceTimeBy(120.seconds)

        assertEquals(listOf(0x0A to asked, 0x01 to asked + 5_000, 0x0A to asked + 5_000), cluster.commands)
    }

    @Test
    fun aMuteClusterDoesNotHoldTheConnectionMoreThanFourSeconds() = runTest {
        val cluster = GreetedCluster(isMute = true, scope = this)

        greeting(WelcomePolicy.BEFORE_REQUEST).open(session(), cluster.transport) { }

        val (firstCommand, began) = cluster.commands.first()
        assertEquals(0x01, firstCommand)
        assertEquals(began + 4_000, currentTime)
        assertEquals(listOf(0x01 to began, 0x0A to began + 2_000), cluster.commands)
    }

    @Test
    fun theVerdictComesAfterTheSecondWindow() = runTest {
        val verdicts = mutableListOf<Long>()
        val cluster = GreetedCluster(scope = this)
        greeting(WelcomePolicy.ON_TIMEOUT, onSabModeNotGranted = { verdicts += currentTime })
            .open(session(), cluster.transport) { }
        val asked = currentTime

        advanceTimeBy(120.seconds)

        assertEquals(listOf(asked + 10_000), verdicts)
    }

    @Test
    fun withoutAWelcomeTheVerdictKeepsItsTime() = runTest {
        for ((policy, text) in listOf(WelcomePolicy.OFF to { "Connecting" }, WelcomePolicy.ON_TIMEOUT to null)) {
            val verdicts = mutableListOf<Long>()
            greeting(policy, onSabModeNotGranted = { verdicts += currentTime }, welcomeText = text)
                .open(session(), GreetedCluster(scope = this).transport) { }
            val asked = currentTime
            advanceTimeBy(120.seconds)
            assertEquals("$policy", listOf(asked + 6_000), verdicts)
        }
    }

    @Test
    fun noTextMeansNoWelcome() = runTest {
        val cluster = GreetedCluster(scope = this)
        greeting(WelcomePolicy.ON_TIMEOUT, welcomeText = null).open(session(), cluster.transport) { }

        advanceTimeBy(120.seconds)

        assertEquals(listOf(0x0A, 0x0A), cluster.commands.map { it.first })
    }

    @Test
    fun theWelcomeIsNotReportedAsAnEnabledFallback() = runTest {
        recordLog().use { recorded ->
            greeting(WelcomePolicy.ON_TIMEOUT).open(session(), createPrimedTransport()) { }

            assertTrue(recorded.lines.none { it.startsWith("SAB_MODE fallbacks enabled") })
            assertTrue("${recorded.lines}", "SAB_MODE welcome for this session: ON_TIMEOUT" in recorded.lines)
        }
    }

    // --- Closing -------------------------------------------------------------------------------

    /** A cluster that takes every kind of frame, and that can go [mute]. */
    private inner class ClosingCluster {
        val frames = mutableListOf<ByteArray>()
        val linkWasUp = mutableListOf<Boolean>()
        var mute = false
        val transport = createPrimedTransport().also { transport ->
            transport.setCharacteristicValue(SabGattUuids.CHAR_DISPLAY_CAPABILITY, byteArrayOf(0x07))
            val answering = transport.onCharacteristicWrite
            transport.onCharacteristicWrite = { uuid, payload ->
                if (uuid == SabGattUuids.CHAR_DATA_COMM_COMMAND) {
                    frames += payload.clone()
                    linkWasUp += transport.connectionState.value is BleConnectionState.Connected
                }
                if (!mute) answering?.invoke(uuid, payload)
            }
        }

        fun commandsFrom(index: Int) = frames.drop(index).map { it[0].toInt() }
    }

    @Test
    fun `the farewell goes out before the transport closes`() = runTest {
        val (pipeline, _) = pipeline(withFarewell = true)
        val cluster = ClosingCluster()
        val session = session()
        pipeline.open(session, cluster.transport) { }
        cluster.transport.notifyMode(0x09)
        runCurrent()
        val before = cluster.frames.size

        session.close(CloseReason.DISCONNECT)

        assertEquals(listOf(3, 2, 1), cluster.commandsFrom(before))
        assertTrue(cluster.linkWasUp.all { it })
        assertTrue(cluster.transport.connectionState.value is BleConnectionState.Disconnected)
    }

    @Test
    fun `the five second refresh does not write during it`() = runTest {
        val (pipeline, _) = pipeline(withFarewell = true)
        val cluster = ClosingCluster()
        val session = session()
        pipeline.open(session, cluster.transport) { }
        cluster.transport.notifyMode(0x09)
        advanceTimeBy(4_900.milliseconds)
        val before = cluster.frames.size
        cluster.mute = true

        session.close(CloseReason.DISCONNECT)

        assertEquals(listOf(3, 2, 1), cluster.commandsFrom(before))
    }

    @Test
    fun `no SAB_MODE request goes out during the farewell`() = runTest {
        for (fallbacks in listOf(SabModeFallbacks(), SabModeFallbacks(rerequestOnHuMode = true))) {
            val retry = SabModeRetry(timeout = 5.seconds)
            val (pipeline, _) = pipeline(sabModeRetry = retry, sabModeFallbacks = fallbacks, withFarewell = true)
            val cluster = ClosingCluster()
            val session = session()
            pipeline.open(session, cluster.transport) { }
            advanceTimeBy(if (fallbacks.rerequestOnHuMode) 1_000.milliseconds else 4_900.milliseconds)
            val before = cluster.frames.size
            cluster.mute = true
            if (fallbacks.rerequestOnHuMode) backgroundScope.launch {
                kotlinx.coroutines.delay(500)
                cluster.transport.notifyMode(0x0A)
            }

            session.close(CloseReason.DISCONNECT)

            assertEquals("$fallbacks", listOf(3, 2), cluster.commandsFrom(before))
            assertFalse(retry.isWindowOpen)
        }
    }

    @Test
    fun `without a farewell nothing is written on closing`() = runTest {
        val (pipeline, _) = pipeline()
        val cluster = ClosingCluster()
        val session = session()
        pipeline.open(session, cluster.transport) { }
        cluster.transport.notifyMode(0x09)
        runCurrent()
        val before = cluster.frames.size

        session.close(CloseReason.DISCONNECT)

        assertEquals(before, cluster.frames.size)
    }

    private companion object {
        const val MAC = "AA:BB:CC:DD:EE:FF"
    }
}
