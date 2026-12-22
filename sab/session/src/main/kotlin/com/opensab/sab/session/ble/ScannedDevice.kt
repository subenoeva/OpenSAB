package com.opensab.sab.session.ble

import com.opensab.logging.DeviceAlias

data class ScannedDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val isSabCompatible: Boolean = true
) {
    override fun toString(): String =
        "ScannedDevice(${DeviceAlias.of(address)}, rssi=$rssi, isSabCompatible=$isSabCompatible)"
}
