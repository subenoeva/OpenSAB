package com.opensab.sab.session

import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.DeviceInformation
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.BondController
import com.opensab.sab.session.ble.BondEvent
import com.opensab.sab.session.ble.BondFailedException
import com.opensab.sab.session.ble.BondState
import com.opensab.sab.session.ble.BondTimedOutException
import com.opensab.sab.session.ble.DefaultDeviceBonder
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.ble.ScannedDevice
import com.opensab.sab.session.crypto.DefaultSecuritySessionManager
import com.opensab.sab.session.crypto.InMemorySecureKeyStore
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.DefaultVehicleInfoReader
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.KnownVehicleCodec
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import com.opensab.sab.session.vehicle.VehicleProfile
import com.opensab.sab.session.vehicle.VehicleProfileCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import kotlin.time.Duration.Companion.seconds

/** The rider may share the journal: nothing in it, stack traces included, may identify them or their motorcycle. */
class SessionLogPrivacyTest {

    private val lines = Collections.synchronizedList(mutableListOf<String>())
    private val sink = LogSink { _, t, message, args ->
        lines += (if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)) +
            t?.stackTraceToString().orEmpty()
    }

    @Before
    fun install() = Log.install(sink)

    @After
    fun uninstall() = Log.uninstall(sink)

    private fun assertPrivate(vararg texts: String = lines.toTypedArray()) {
        assertTrue("nothing was recorded", texts.isNotEmpty())
        val leaks = texts.filter { text -> SECRETS.any { text.contains(it, ignoreCase = true) } }
        assertEquals("personal data in clear", emptyList<String>(), leaks)
    }

    @Test
    fun `a session opens and closes without its address`() = runBlocking {
        SabSession(7L, MAC, SessionOrigin.RECEIVER, Dispatchers.Default, stallThreshold = null, onCloseRequested = { _, _ -> })
            .close(CloseReason.DISCONNECT)
        assertPrivate()
    }

    @Test
    fun `pairing is logged without the address`() = runTest {
        listOf(BondState.BONDED, BondState.BONDING, BondState.NONE).forEach { state ->
            DefaultDeviceBonder(SilentBondController(state), 1.seconds).ensureBonded(MAC)
                .onFailure { Log.e(it, "failed") }
        }
        assertPrivate()
    }

    @Test
    fun `the handshake is logged without the address`() = runBlocking {
        val transport = MockGattTransport().apply {
            connect()
            setCharacteristicValue(SabGattUuids.CHAR_SECURITY_STATUS, byteArrayOf(0x01))
        }
        val keys = InMemorySecureKeyStore()
        DefaultSecuritySessionManager(keys).establishSession(MAC, transport).onFailure { Log.e(it, "failed") }
        keys.saveSessionKey(MAC, ByteArray(16))
        DefaultSecuritySessionManager(keys).establishSession(MAC, transport)
        DefaultVehicleInfoReader().readVehicleIdentity(MAC, transport)
        assertPrivate()
    }

    @Test
    fun `the cluster capabilities are logged without the name of the motorcycle`() {
        VehicleCapabilitiesHolder().adopt(VEHICLE)
        assertPrivate()
    }

    @Test
    fun `a corrupt record never reaches the log`() {
        KnownVehicleCodec.decode("""{"macAddress":"$MAC","displayName":"$NAME",""")
        VehicleProfileCodec.decode("""{"name":"$NAME",""")
        assertPrivate()
    }

    @Test
    fun `the failures the service logs carry no address`() = assertPrivate(
        BondFailedException(MAC, reason = 1).toString(),
        BondTimedOutException(MAC, 30.seconds).toString(),
        TransportUnreachableException(MAC, null).toString()
    )

    @Test
    fun `no model prints what identifies the rider`() = assertPrivate(
        VEHICLE.toString(),
        VehicleProfile(name = NAME).toString(),
        VEHICLE.deviceInfo.toString(),
        ScannedDevice(NAME, MAC, rssi = -50).toString(),
        BondEvent(MAC, BondState.NONE, reason = 1).toString(),
        SessionCommand.Start(MAC, SessionOrigin.RECEIVER, startId = 1).toString(),
        SecuritySession(MAC, ByteArray(16)).toString()
    )

    @Test
    fun `a failure says which motorcycle by its alias alone`() {
        val text = SessionFailure(
            MAC, SessionOrigin.RECEIVER, IllegalStateException("$NAME at $MAC"), SessionAttemptId("attempt")
        ).toString()

        assertTrue("got $text", text.contains(DeviceAlias.of(MAC)))
        assertTrue("got $text", text.contains("IllegalStateException"))
        assertPrivate(text)
    }

    private class SilentBondController(private val state: BondState) : BondController {
        override val bondEvents = MutableSharedFlow<BondEvent>()
        override fun bondState(macAddress: String) = state
        override fun createBond(macAddress: String) = false
    }

    private companion object {
        const val MAC = "02:00:00:AB:CD:EF"
        const val NAME = "Laura's bike"
        const val SERIAL = "SERIAL-778899"
        val SECRETS = listOf(MAC, NAME, SERIAL)
        val VEHICLE = KnownVehicle(
            macAddress = MAC,
            displayName = NAME,
            vehicleInfo = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.fromCode(2), 1, "0583", DestinationId.fromCode(2)),
            deviceInfo = DeviceInformation(serialNumber = SERIAL)
        )
    }
}
