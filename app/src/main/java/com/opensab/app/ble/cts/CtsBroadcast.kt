package com.opensab.app.ble.cts

import android.bluetooth.BluetoothAdapter
import android.content.Intent

/** What a system broadcast means to the clock server. */
internal sealed interface CtsBroadcast {

    /** [adjustReason] is the bit field the Current Time characteristic carries. */
    data class TimeChanged(val adjustReason: Byte) : CtsBroadcast

    /** The GATT server does not survive it, and nothing tells its callback. */
    data object BluetoothOff : CtsBroadcast

    companion object {
        const val MANUAL_UPDATE: Byte = 1
        const val TIME_ZONE_CHANGE: Byte = 4

        fun of(action: String?, adapterState: Int): CtsBroadcast? = when (action) {
            Intent.ACTION_TIME_CHANGED -> TimeChanged(MANUAL_UPDATE)
            Intent.ACTION_TIMEZONE_CHANGED -> TimeChanged(TIME_ZONE_CHANGE)
            BluetoothAdapter.ACTION_STATE_CHANGED -> when (adapterState) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> BluetoothOff
                else -> null
            }
            else -> null
        }
    }
}
