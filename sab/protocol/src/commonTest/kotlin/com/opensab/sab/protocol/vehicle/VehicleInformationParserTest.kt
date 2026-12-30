package com.opensab.sab.protocol.vehicle

import kotlin.test.assertEquals
import kotlin.test.Test

class VehicleInformationParserTest {

    @Test
    fun switchTypeFromCodeMappings() {
        assertEquals(SwitchType.TYPE_A, SwitchType.fromCode(0x01))
        assertEquals(SwitchType.TYPE_B, SwitchType.fromCode(0x02))
        assertEquals(SwitchType.UNKNOWN, SwitchType.fromCode(0x03))
        assertEquals(SwitchType.UNKNOWN, SwitchType.fromCode(0x99))
    }

    @Test
    fun destinationIdFromCodeMappings() {
        assertEquals(DestinationId.EU, DestinationId.fromCode(0x01))
        assertEquals(DestinationId.GERMANY, DestinationId.fromCode(0x02))
        assertEquals(DestinationId.FRANCE, DestinationId.fromCode(0x03))
        assertEquals(DestinationId.JAPAN, DestinationId.fromCode(0x06))
        assertEquals(DestinationId.UNKNOWN, DestinationId.fromCode(0x77))
    }

    @Test
    fun parseSeriesCode_realFieldTelemetryCb650r_returns0536() {
        // Read from a CB650R 2024: [0x36, 0x05], uint16 little-endian 0x0536 -> "0536".
        val bytes = byteArrayOf(0x36, 0x05)
        val seriesCode = VehicleInfoParsers.parseSeriesCode(bytes)
        assertEquals("0536", seriesCode)
    }

    @Test
    fun parseSeriesCode_cb350Pair_returns052B() {
        // CB350's series/model pair is ("K3RA", "052B").
        // uint16 little-endian for 0x052B is bytes [0x2B, 0x05].
        val bytes = byteArrayOf(0x2B, 0x05)
        val seriesCode = VehicleInfoParsers.parseSeriesCode(bytes)
        assertEquals("052B", seriesCode)
    }

    @Test
    fun parseSeriesCode_invalidLengthsAndNull_returnsEmptyString() {
        assertEquals("", VehicleInfoParsers.parseSeriesCode(null))
        assertEquals("", VehicleInfoParsers.parseSeriesCode(byteArrayOf()))
        assertEquals("", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x36, 0x05, 0x01)))
        assertEquals("", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x36, 0x05, 0x01, 0x00, 0x00)))
    }

    @Test
    fun parseSeriesCode_acceptsOneTwoAndFourBytes() {
        assertEquals("36", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x36)))
        assertEquals("0536", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x36, 0x05)))
        assertEquals("00010536", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x36, 0x05, 0x01, 0x00)))
        assertEquals("FFFFFFFF", VehicleInfoParsers.parseSeriesCode(ByteArray(4) { -1 }))
    }

    @Test
    fun parseSingleByteOrNull_tellsAbsentFromZero() {
        assertEquals(null, VehicleInfoParsers.parseSingleByteOrNull(byteArrayOf()))
        assertEquals(null, VehicleInfoParsers.parseSingleByteOrNull(null))
        assertEquals(0, VehicleInfoParsers.parseSingleByteOrNull(byteArrayOf(0)))
        assertEquals(255, VehicleInfoParsers.parseSingleByteOrNull(byteArrayOf(-1)))
    }

    @Test
    fun parseSeriesCode_formatsAsFourUppercaseHexDigits() {
        assertEquals("000A", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0x0A, 0x00)))
        assertEquals("0FFF", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0xFF.toByte(), 0x0F.toByte())))
        assertEquals("BEEF", VehicleInfoParsers.parseSeriesCode(byteArrayOf(0xEF.toByte(), 0xBE.toByte())))
    }

    @Test
    fun equalVehicleInformationUsesTheContentsOfDisplayCapabilities() {
        val vehicle = VehicleInformation(
            1, byteArrayOf(3, 5), SwitchType.TYPE_A, 7, "ABCD", DestinationId.EU
        )
        val copy = vehicle.copy(displayCapability = byteArrayOf(3, 5))
        assertEquals(vehicle, copy)
        assertEquals(vehicle.hashCode(), copy.hashCode())
        kotlin.test.assertNotEquals(vehicle, copy.copy(displayCapability = byteArrayOf(3, 6)))
    }

    @Test
    fun deviceDescriptionOmitsTheSerialNumber() {
        val device = DeviceInformation(serialNumber = "synthetic-serial")
        kotlin.test.assertFalse(device.toString().contains("synthetic-serial"))
    }
}
