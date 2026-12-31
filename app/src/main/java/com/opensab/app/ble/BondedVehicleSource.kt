package com.opensab.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log

data class BondedDevice(val name: String?, val macAddress: String) {
    override fun toString(): String = "BondedDevice(${DeviceAlias.of(macAddress)})"
}

fun interface BondedVehicleSource {
    /** Every device this phone is paired with; empty without permission or with Bluetooth off. */
    fun bonded(): List<BondedDevice>
}

class AndroidBondedVehicleSource(context: Context) : BondedVehicleSource {

    private val adapter = context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    override fun bonded(): List<BondedDevice> = try {
        adapter?.bondedDevices.orEmpty().map { BondedDevice(it.name, it.address) }
    } catch (denied: SecurityException) {
        Log.w(denied, "The paired devices cannot be read without the Bluetooth permission")
        emptyList()
    }
}

internal object BondedVehicles {

    /** What the Bluetooth unit of the motorcycle calls itself. */
    const val NAME_PREFIX = "HONDA BTU"

    /** The ones on file, and those that say by their name what they are. */
    fun motorcyclesIn(bonded: List<BondedDevice>, knownMacs: Set<String>): List<BondedDevice> = bonded.filter { device ->
        knownMacs.any { it.equals(device.macAddress, ignoreCase = true) } ||
            device.name?.startsWith(NAME_PREFIX, ignoreCase = true) == true
    }
}
