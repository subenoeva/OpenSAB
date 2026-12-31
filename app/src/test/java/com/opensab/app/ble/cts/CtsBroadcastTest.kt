package com.opensab.app.ble.cts

import android.bluetooth.BluetoothAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CtsBroadcastTest {

    private fun of(action: String?, state: Int = BluetoothAdapter.ERROR) = CtsBroadcast.of(action, state)

    @Test
    fun aClockSetByHandAndANewTimeZoneSayWhy() {
        assertEquals(CtsBroadcast.TimeChanged(1), of("android.intent.action.TIME_SET"))
        assertEquals(CtsBroadcast.TimeChanged(4), of("android.intent.action.TIMEZONE_CHANGED"))
    }

    @Test
    fun bluetoothTakesTheServerWithItWhenItGoesOff() {
        val changed = BluetoothAdapter.ACTION_STATE_CHANGED

        assertEquals(CtsBroadcast.BluetoothOff, of(changed, BluetoothAdapter.STATE_TURNING_OFF))
        assertEquals(CtsBroadcast.BluetoothOff, of(changed, BluetoothAdapter.STATE_OFF))
        assertNull(of(changed, BluetoothAdapter.STATE_TURNING_ON))
        assertNull(of(changed, BluetoothAdapter.STATE_ON))
        assertNull(of(changed))
    }

    @Test
    fun anythingElseIsIgnored() {
        assertNull(of(null))
        assertNull(of("android.intent.action.BATTERY_LOW", BluetoothAdapter.STATE_OFF))
    }
}
