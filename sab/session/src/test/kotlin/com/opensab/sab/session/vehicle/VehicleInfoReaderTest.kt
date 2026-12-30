package com.opensab.sab.session.vehicle

import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.BleDisconnectedException
import com.opensab.sab.session.ble.BleTimeoutException
import com.opensab.sab.session.ble.GattCharacteristicNotFoundException
import com.opensab.sab.session.ble.GattOperationFailedException
import com.opensab.sab.session.ble.GattServiceNotFoundException
import com.opensab.sab.session.ble.MockGattTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class VehicleInfoReaderTest {

    private fun hexToLittleEndianBytes(hex: String): ByteArray {
        val value = hex.toInt(16)
        return byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
    }

    private suspend fun readWithSeriesBytes(
        seriesBytes: ByteArray,
        stored: VehicleProfile? = null
    ): KnownVehicle {
        val transport = MockGattTransport()
        transport.connect()
        transport.setCharacteristicValue(SabGattUuids.CHAR_VEHICLE_TYPE, byteArrayOf(0x01))
        transport.setCharacteristicValue(
            SabGattUuids.CHAR_DISPLAY_CAPABILITY,
            byteArrayOf(0x01, 0x02, 0x03)
        )
        transport.setCharacteristicValue(SabGattUuids.CHAR_SWITCH_TYPE, byteArrayOf(0x02))
        transport.setCharacteristicValue(SabGattUuids.CHAR_CATEGORY_ID, byteArrayOf(0x01))
        transport.setCharacteristicValue(
            SabGattUuids.CHAR_SERIES_CODE,
            seriesBytes
        )
        transport.setCharacteristicValue(SabGattUuids.CHAR_DESTINATION_ID, byteArrayOf(0x02))

        val reader = DefaultVehicleInfoReader()
        return reader.readVehicleIdentity("02:00:00:12:34:56", transport, stored)
            .getOrThrow()
    }

    private suspend fun readWithSeries(
        seriesCode: String,
        stored: VehicleProfile? = null
    ): KnownVehicle = readWithSeriesBytes(hexToLittleEndianBytes(seriesCode), stored)

    @Test
    fun readVehicleIdentitySuccess() = runBlocking {
        val transport = MockGattTransport()
        transport.connect()

        // Populate mock VehicleInformation characteristics
        transport.setCharacteristicValue(SabGattUuids.CHAR_VEHICLE_TYPE, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DISPLAY_CAPABILITY, byteArrayOf(0x01, 0x02, 0x03))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SWITCH_TYPE, byteArrayOf(0x02)) // TYPE_B
        transport.setCharacteristicValue(SabGattUuids.CHAR_CATEGORY_ID, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SERIES_CODE, byteArrayOf(0x36, 0x05))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DESTINATION_ID, byteArrayOf(0x01)) // EU ("ED")
        transport.setCharacteristicValue(SabGattUuids.CHAR_DFU_FIRMWARE_VERSION, byteArrayOf(0x01, 0x04))

        val reader: VehicleInfoReader = DefaultVehicleInfoReader()
        val mac = "02:00:00:12:34:56"
        val result = reader.readVehicleIdentity(mac, transport, stored = VehicleProfile(name = "My CB650R"))

        assertTrue("Expected readVehicleIdentity success", result.isSuccess)
        val vehicle = result.getOrNull()!!

        assertEquals(mac, vehicle.macAddress)
        assertEquals("My CB650R", vehicle.displayName)
        assertEquals(0x01, vehicle.vehicleInfo.vehicleType)
        assertEquals(SwitchType.TYPE_B, vehicle.vehicleInfo.switchType)
        assertEquals("0536", vehicle.vehicleInfo.seriesCode)
        assertEquals(DestinationId.EU, vehicle.vehicleInfo.destinationId)

        assertNotNull(vehicle.firmwareVersion)
        assertEquals("01.04", vehicle.firmwareVersion?.versionString)
    }

    @Test
    fun reidentificationKeepsTheStoredClusterDisplay() = runBlocking {
        val stored = VehicleProfile("Mi CB", BodyStyle.NAKED, ClusterDisplay.SEGMENT)
        val vehicle = readWithSeries("0583", stored)
        assertEquals("Mi CB", vehicle.displayName)
        assertEquals(BodyStyle.NAKED, vehicle.bodyStyle)
        assertEquals(ClusterDisplay.SEGMENT, vehicle.clusterDisplay)
    }

    @Test
    fun aStoredProfileWithoutANameGetsTheDefaultName() = runBlocking {
        assertEquals(
            "Honda 0583",
            readWithSeries("0583", VehicleProfile(clusterDisplay = ClusterDisplay.SEGMENT)).displayName
        )
    }

    @Test
    fun aNeverSeenVehicleGetsTheDefaultProfile() = runBlocking {
        val vehicle = readWithSeries("0536", stored = null)
        assertEquals("Honda 0536", vehicle.displayName)
        assertEquals(BodyStyle.GENERIC, vehicle.bodyStyle)
        assertEquals(ClusterDisplay.COLOR, vehicle.clusterDisplay)
    }

    @Test
    fun anEmptySeriesNamesTheMotorcycleWithoutADanglingSpace() {
        assertEquals("Honda Motorcycle", defaultVehicleName(""))
        assertEquals("Honda Motorcycle", defaultVehicleName("   "))
    }

    @Test
    fun fallsBackToTheSeriesCodeAsTheDisplayName() = runBlocking {
        val vehicle = readWithSeries("9999")

        assertEquals("Honda 9999", vehicle.displayName)
    }

    @Test
    fun parsesASeriesCodeWithHexLetters() = runBlocking {
        val vehicle = readWithSeries("052B")

        assertEquals("052B", vehicle.vehicleInfo.seriesCode)
    }

    @Test
    fun resolvesRawBytes3605To0536() = runBlocking {
        // Field evidence (2026-08-28, CB650R 2024): CHAR_SERIES_CODE returns bytes [0x36, 0x05].
        val vehicle = readWithSeriesBytes(byteArrayOf(0x36, 0x05))

        assertEquals("0536", vehicle.vehicleInfo.seriesCode)
        assertEquals("Honda 0536", vehicle.displayName)
    }

    /** Every field answered, each one with something an unknown value cannot be mistaken for. */
    private fun answering() = MockGattTransport().apply {
        connect()
        COMPLETE.forEach { (uuid, value) -> setCharacteristicValue(uuid, value) }
    }

    private fun answeringAllBut(vararg missing: UUID) = MockGattTransport().apply {
        connect()
        (COMPLETE - missing.toSet()).forEach { (uuid, value) -> setCharacteristicValue(uuid, value) }
    }

    private suspend fun identify(transport: MockGattTransport): Result<KnownVehicle> =
        DefaultVehicleInfoReader().readVehicleIdentity("02:00:00:12:34:56", transport)

    private fun assertOnlyUnknown(uuid: UUID, vehicle: KnownVehicle) {
        val known = VehicleInformation(1, byteArrayOf(7), SwitchType.TYPE_B, 3, "0536", DestinationId.GERMANY)
        val expected = when (uuid) {
            SabGattUuids.CHAR_VEHICLE_TYPE -> known.copy(vehicleType = 0xFF)
            SabGattUuids.CHAR_DISPLAY_CAPABILITY -> known.copy(displayCapability = ByteArray(0))
            SabGattUuids.CHAR_SWITCH_TYPE -> known.copy(switchType = SwitchType.UNKNOWN)
            SabGattUuids.CHAR_CATEGORY_ID -> known.copy(categoryId = 0)
            SabGattUuids.CHAR_SERIES_CODE -> known.copy(seriesCode = "")
            else -> known.copy(destinationId = DestinationId.UNKNOWN)
        }
        assertEquals("$uuid", expected, vehicle.vehicleInfo)
    }

    @Test
    fun eachMissingFieldReadsAsUnknown() = runBlocking {
        for (uuid in COMPLETE.keys) {
            assertOnlyUnknown(uuid, identify(answeringAllBut(uuid)).getOrThrow())
        }
    }

    @Test
    fun anEmptyPayloadAndAGattErrorAreUnknownToo() = runBlocking {
        for (uuid in COMPLETE.keys) {
            val empty = answering().apply { setCharacteristicValue(uuid, byteArrayOf()) }
            assertOnlyUnknown(uuid, identify(empty).getOrThrow())

            val refusing = answering().apply {
                onCharacteristicRead = { if (it == uuid) throw GattOperationFailedException("Read of $it", 0x02) }
            }
            assertOnlyUnknown(uuid, identify(refusing).getOrThrow())
        }
    }

    @Test
    fun aMissingSwitchTypeIsNotAFourWayPad() = runBlocking {
        val vehicle = identify(answeringAllBut(SabGattUuids.CHAR_SWITCH_TYPE)).getOrThrow()

        assertFalse(VehicleCapabilities.from(vehicle).fourWayPad)
    }

    /** That is trouble with the link: nothing it leaves out may be made up. */
    @Test
    fun aLinkLostHalfwayIsAFailure() = runBlocking {
        for (cause in listOf(BleDisconnectedException(), BleTimeoutException("Read"))) {
            var reads = 0
            val transport = answering().apply { onCharacteristicRead = { if (++reads == 3) throw cause } }

            assertSame(cause, identify(transport).exceptionOrNull())
            assertEquals(3, reads)
        }
    }

    @Test
    fun aPeripheralWithoutTheServiceIsNotAMotorcycle() = runBlocking {
        val transport = answering().apply { absentServices += SabGattUuids.SERVICE_VEHICLE_INFO }

        val failure = identify(transport).exceptionOrNull()

        assertTrue("got $failure", failure is GattServiceNotFoundException)
    }

    /** For a transport that cannot tell a missing service from a missing characteristic. */
    @Test
    fun sixMissingCharacteristicsAreAMissingService() = runBlocking {
        val all = COMPLETE.keys.toTypedArray()

        val failure = identify(answeringAllBut(*all)).exceptionOrNull()
        assertTrue("got $failure", failure is GattServiceNotFoundException)
        assertEquals(SabGattUuids.SERVICE_VEHICLE_INFO, (failure as GattServiceNotFoundException).serviceUuid)

        assertTrue("one is enough", identify(answeringAllBut(*all.drop(1).toTypedArray())).isSuccess)
    }

    @Test
    fun theStationaryPilotToleratesNothing() = runBlocking {
        for (uuid in COMPLETE.keys) {
            val failure = DefaultVehicleInfoReader.stationaryPilot()
                .readVehicleIdentity("02:00:00:12:34:56", answeringAllBut(uuid)).exceptionOrNull()

            assertTrue("$uuid: got $failure", failure is GattCharacteristicNotFoundException)
        }
    }

    @Test
    fun theMeasuredClusterIsRecognisedFromTheBytesOnTheLink() = runBlocking {
        val transport = MockGattTransport()
        transport.connect()
        transport.setCharacteristicValue(SabGattUuids.CHAR_VEHICLE_TYPE, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DISPLAY_CAPABILITY, byteArrayOf(0x07))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SWITCH_TYPE, byteArrayOf(0x02))
        transport.setCharacteristicValue(SabGattUuids.CHAR_CATEGORY_ID, byteArrayOf(0x01))
        transport.setCharacteristicValue(SabGattUuids.CHAR_SERIES_CODE, byteArrayOf(0x36, 0x05))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DESTINATION_ID, byteArrayOf(0x02))
        transport.setCharacteristicValue(SabGattUuids.CHAR_DFU_FIRMWARE_VERSION, byteArrayOf(0x0A, 0x01))

        val vehicle = DefaultVehicleInfoReader()
            .readVehicleIdentity("02:00:00:12:34:56", transport, stored = null)
            .getOrThrow()

        assertEquals(MeasuredCluster.SERIES_0536_FW_10_01, VehicleCapabilities.from(vehicle).measured)
    }

    private companion object {
        val COMPLETE = linkedMapOf(
            SabGattUuids.CHAR_VEHICLE_TYPE to byteArrayOf(0x01),
            SabGattUuids.CHAR_DISPLAY_CAPABILITY to byteArrayOf(0x07),
            SabGattUuids.CHAR_SWITCH_TYPE to byteArrayOf(0x02),
            SabGattUuids.CHAR_CATEGORY_ID to byteArrayOf(0x03),
            SabGattUuids.CHAR_SERIES_CODE to byteArrayOf(0x36, 0x05),
            SabGattUuids.CHAR_DESTINATION_ID to byteArrayOf(0x02),
        )
    }
}
