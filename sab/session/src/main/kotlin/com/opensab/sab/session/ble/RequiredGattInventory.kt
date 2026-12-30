package com.opensab.sab.session.ble

/**
 * What a session cannot do without, to tell whether a discovery nobody reported had finished: a
 * service seen halfway through can still lack characteristics. VehicleInformation needs none,
 * because what is missing there reads as unknown.
 */
object RequiredGattInventory {

    private val REQUIRED: Map<GattId, List<GattId>> = mapOf(
        GattIds.SERVICE_SECURITY to listOf(
            GattIds.CHAR_SECURITY_STATUS,
            GattIds.CHAR_SECURITY_CONTROL_POINT,
            GattIds.CHAR_SECURITY_DATA_SOURCE
        ),
        GattIds.SERVICE_DATA_COMM to listOf(
            GattIds.CHAR_DATA_COMM_CONTROL_POINT,
            GattIds.CHAR_FUNCTION_NOTIFICATION
        ),
        GattIds.SERVICE_ASSIGNMENT to listOf(GattIds.CHAR_ASSIGNMENT_CONTROL),
        GattIds.SERVICE_VEHICLE_INFO to emptyList()
    )

    /** The UUIDs that are not there. A missing service is named once, without its characteristics. */
    fun missingFrom(snapshot: GattInventorySnapshot?): List<String> =
        REQUIRED.flatMap { (service, characteristics) ->
            val found = snapshot?.services.orEmpty().filter { it.uuid.equals(service.toString(), ignoreCase = true) }
            if (found.isEmpty()) {
                listOf(service.toString())
            } else {
                val present = found.flatMap { it.characteristics }
                characteristics
                    .map { it.toString() }
                    .filter { required -> present.none { it.uuid.equals(required, ignoreCase = true) } }
            }
        }
}
