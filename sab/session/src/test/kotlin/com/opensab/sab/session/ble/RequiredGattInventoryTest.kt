package com.opensab.sab.session.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class RequiredGattInventoryTest {

    @Test
    fun aCompleteInventoryMissesNothing() =
        assertEquals(emptyList<String>(), RequiredGattInventory.missingFrom(completeInventory()))

    @Test
    fun uuidsMatchWhateverTheirCase() {
        val shouting = completeInventory().run {
            copy(services = services.map { service ->
                service.copy(
                    uuid = service.uuid.uppercase(),
                    characteristics = service.characteristics.map { it.copy(uuid = it.uuid.uppercase()) }
                )
            })
        }

        assertEquals(emptyList<String>(), RequiredGattInventory.missingFrom(shouting))
    }

    @Test
    fun eachRequiredCharacteristicIsNamedWhenItIsMissing() {
        val required = REQUIRED.values.flatten()
        assertEquals(6, required.size)
        for (characteristic in required) {
            assertEquals(
                listOf(characteristic.toString()),
                RequiredGattInventory.missingFrom(completeInventory().without(characteristic))
            )
        }
    }

    @Test
    fun eachRequiredServiceIsNamedWhenItIsMissing() {
        for (service in REQUIRED.keys) {
            val inventory = completeInventory().run { copy(services = services.filter { it.uuid != service.toString() }) }

            assertEquals(listOf(service.toString()), RequiredGattInventory.missingFrom(inventory))
        }
    }

    /** What is missing there reads as unknown later on. */
    @Test
    fun vehicleInformationNeedsNoCharacteristic() {
        val vehicleInfo = completeInventory().services.single { it.uuid == GattIds.SERVICE_VEHICLE_INFO.toString() }

        assertEquals(emptyList<GattCharacteristicInfo>(), vehicleInfo.characteristics)
        assertEquals(emptyList<String>(), RequiredGattInventory.missingFrom(completeInventory()))
    }

    @Test
    fun noInventoryMissesTheFourServices() =
        assertEquals(REQUIRED.keys.map { it.toString() }.toSet(), RequiredGattInventory.missingFrom(null).toSet())
}

/** Written out here, not read from the production table, so a change there has to be meant. */
private val REQUIRED = mapOf(
    GattIds.SERVICE_SECURITY to listOf(
        GattIds.CHAR_SECURITY_STATUS, GattIds.CHAR_SECURITY_CONTROL_POINT, GattIds.CHAR_SECURITY_DATA_SOURCE
    ),
    GattIds.SERVICE_DATA_COMM to listOf(GattIds.CHAR_DATA_COMM_CONTROL_POINT, GattIds.CHAR_FUNCTION_NOTIFICATION),
    GattIds.SERVICE_ASSIGNMENT to listOf(GattIds.CHAR_ASSIGNMENT_CONTROL),
    GattIds.SERVICE_VEHICLE_INFO to emptyList(),
)

internal fun completeInventory() = GattInventorySnapshot(
    services = REQUIRED.map { (service, characteristics) ->
        GattServiceInfo(
            uuid = service.toString(),
            instanceId = 0,
            type = 0,
            includedServiceUuids = emptyList(),
            characteristics = characteristics.map { GattCharacteristicInfo(it.toString(), 0, 0, 0, emptyList()) }
        )
    },
    negotiatedMtu = 247
)

internal fun GattInventorySnapshot.without(characteristic: GattId) = copy(
    services = services.map { service ->
        service.copy(characteristics = service.characteristics.filter { it.uuid != characteristic.toString() })
    }
)
