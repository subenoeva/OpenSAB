package com.opensab.sab.session.vehicle

import com.opensab.logging.DeviceAlias
import com.opensab.sab.session.nowMillis
import com.opensab.logging.Log
import com.opensab.sab.session.ble.GattIds as SabGattUuids
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersionParser
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInfoParsers
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.protocol.vehicle.VehicleType
import com.opensab.sab.session.ble.GattCharacteristicNotFoundException
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattOperationFailedException
import com.opensab.sab.session.ble.GattServiceNotFoundException
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.runCatchingCancellable

interface VehicleInfoReader {
    suspend fun readVehicleIdentity(
        macAddress: String,
        transport: GattTransport,
        stored: VehicleProfile? = null
    ): Result<KnownVehicle>
}

/** The honest fallback for a series the rider never named: `Honda <series>`, or the plain
 * marque when the BTU itself reports an empty series code. */
fun defaultVehicleName(seriesCode: String): String =
    seriesCode.trim().takeIf { it.isNotEmpty() }?.let { "Honda $it" } ?: "Honda Motorcycle"

/**
 * Reads the VehicleInformation characteristics one by one. When [tolerant], one the BTU does not have
 * or will not give reads as null, which is a value nobody knows. Trouble with the link, or a peripheral
 * without the service, is always a failure.
 */
private class IdentityFields(private val transport: GattTransport, private val tolerant: Boolean) {
    private var reads = 0
    private var absent = 0

    suspend fun readOrNull(characteristic: GattId): ByteArray? {
        reads++
        return transport.readCharacteristic(SabGattUuids.SERVICE_VEHICLE_INFO, characteristic).getOrElse { cause ->
            if (!tolerant) throw cause
            when (cause) {
                is GattCharacteristicNotFoundException -> absent++
                is GattOperationFailedException -> Unit
                else -> throw cause
            }
            Log.w(cause, "Vehicle information %s reads as unknown", characteristic)
            null
        }
    }

    /** A BTU has at least one. With none, the transport may not be able to tell that the service is missing. */
    fun requireAny() {
        if (absent == reads) throw GattServiceNotFoundException(SabGattUuids.SERVICE_VEHICLE_INFO)
    }
}

/** An identity field the BTU leaves out is unknown, and the session goes on without it. */
class DefaultVehicleInfoReader private constructor(private val requirePilot: Boolean) : VehicleInfoReader {
    constructor() : this(false)

    companion object {
        /** The stationary iOS pilot only supports the previously measured color cluster and pad. */
        fun stationaryPilot() = DefaultVehicleInfoReader(true)
    }

    override suspend fun readVehicleIdentity(
        macAddress: String,
        transport: GattTransport,
        stored: VehicleProfile?
    ): Result<KnownVehicle> = runCatchingCancellable {
        Log.d("Reading vehicle information from GATT for ${DeviceAlias.of(macAddress)}")

        val fields = IdentityFields(transport, tolerant = !requirePilot)
        val typeBytes = fields.readOrNull(SabGattUuids.CHAR_VEHICLE_TYPE)
        val displayCapBytes = fields.readOrNull(SabGattUuids.CHAR_DISPLAY_CAPABILITY)
        val switchTypeBytes = fields.readOrNull(SabGattUuids.CHAR_SWITCH_TYPE)
        val categoryIdBytes = fields.readOrNull(SabGattUuids.CHAR_CATEGORY_ID)
        val seriesCode = VehicleInfoParsers.parseSeriesCode(fields.readOrNull(SabGattUuids.CHAR_SERIES_CODE))
        val destIdBytes = fields.readOrNull(SabGattUuids.CHAR_DESTINATION_ID)
        fields.requireAny()

        if (requirePilot) {
            require(typeBytes?.size == 1 && categoryIdBytes?.size == 1 && destIdBytes?.size == 1) {
                "Malformed vehicle identity"
            }
            require(switchTypeBytes.contentEquals(byteArrayOf(0)) && displayCapBytes.contentEquals(byteArrayOf(7))) {
                "Unsupported controls or display for the stationary pilot"
            }
        }

        val vehicleInfo = VehicleInformation(
            vehicleType = VehicleInfoParsers.parseSingleByteOrNull(typeBytes) ?: VehicleType.UNKNOWN,
            displayCapability = displayCapBytes ?: ByteArray(0),
            // Not RESERVED, which is a pad with four ways.
            switchType = VehicleInfoParsers.parseSingleByteOrNull(switchTypeBytes)?.let(SwitchType::fromCode)
                ?: SwitchType.UNKNOWN,
            categoryId = VehicleInfoParsers.parseSingleByte(categoryIdBytes),
            seriesCode = seriesCode,
            destinationId = VehicleInfoParsers.parseSingleByteOrNull(destIdBytes)?.let(DestinationId::fromCode)
                ?: DestinationId.UNKNOWN
        )

        // Firmware is optional for Android. The pilot requires the measured version.
        val fwBytes = transport.readCharacteristic(
            SabGattUuids.SERVICE_DFU,
            SabGattUuids.CHAR_DFU_FIRMWARE_VERSION
        ).getOrNull()
        if (requirePilot) require(fwBytes?.size == 2) { "Malformed pilot firmware version" }
        val firmwareVersion = FirmwareVersionParser.parse(fwBytes)

        val displayName = stored?.name ?: defaultVehicleName(seriesCode)
        val bodyStyle = stored?.bodyStyle ?: BodyStyle.GENERIC
        val clusterDisplay = stored?.clusterDisplay ?: ClusterDisplay.COLOR
        val vehicle = KnownVehicle(
            macAddress = macAddress,
            displayName = displayName,
            vehicleInfo = vehicleInfo,
            deviceInfo = null,
            firmwareVersion = firmwareVersion,
            lastConnectedTimestamp = nowMillis(),
            bodyStyle = bodyStyle,
            clusterDisplay = clusterDisplay
        )
        if (requirePilot) {
            require(MeasuredCluster.of(vehicle) == MeasuredCluster.SERIES_0536_FW_10_01) {
                "Unsupported cluster for the stationary pilot"
            }
        }
        Log.i("Identity: series %s, profile %s/%s", seriesCode, bodyStyle, clusterDisplay)
        vehicle
    }
}
