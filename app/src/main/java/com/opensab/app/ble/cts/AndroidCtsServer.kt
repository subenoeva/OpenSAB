package com.opensab.app.ble.cts

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.ble.cts.CtsData
import com.opensab.sab.session.ble.cts.CtsServer
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Android implementation of [CtsServer] hosting Current Time Service (CTS 0x1805)
 * so the motorcycle cluster can calibrate its onboard clock.
 */
class AndroidCtsServer(
    private val context: Context
) : CtsServer {

    private val lifecycle = CtsLifecycle<Serving> { it.close() }

    /** Everything one start owns, so that closing it late cannot touch the one that replaced it. */
    private inner class Serving(private val run: CtsLifecycle<Serving>.Run) {
        private val service = clockService()
        private val subscribers = ConcurrentHashMap.newKeySet<BluetoothDevice>()

        @Volatile
        private var server: BluetoothGattServer? = null

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    ?: BluetoothAdapter.ERROR
                val broadcast = CtsBroadcast.of(intent?.action, state) ?: return
                // Unregistering does not take back a broadcast already on its way.
                if (!run.isCurrent) return
                Log.d("CTS received $broadcast")
                when (broadcast) {
                    is CtsBroadcast.TimeChanged -> notify(broadcast.adjustReason)
                    CtsBroadcast.BluetoothOff -> run.endIfCurrent()
                }
            }
        }

        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                if (status != BluetoothGatt.GATT_SUCCESS) Log.w("The CTS service was not added: status=$status")
                run.settle(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicReadRequest(
                device: BluetoothDevice,
                requestId: Int,
                offset: Int,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (!run.isCurrent) return
                Log.d("CTS onCharacteristicReadRequest: uuid=${characteristic.uuid} from ${DeviceAlias.of(device.address)}")
                when (characteristic.uuid) {
                    SabGattUuids.CHAR_CTS_CURRENT_TIME -> {
                        val payload = CtsData.buildCurrentTimePayload()
                        sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, payload)
                    }
                    SabGattUuids.CHAR_CTS_LOCAL_TIME_INFO -> {
                        val payload = CtsData.buildLocalTimeInfoPayload()
                        sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, payload)
                    }
                    else -> {
                        sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                    }
                }
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (!run.isCurrent) return
                Log.d("CTS onDescriptorWriteRequest: uuid=${descriptor.uuid} from ${DeviceAlias.of(device.address)}")
                if (descriptor.uuid == SabGattUuids.DESCRIPTOR_CCCD) {
                    if (value != null && value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                        Log.i("Device ${DeviceAlias.of(device.address)} subscribed to CTS notifications")
                        subscribers.add(device)
                    } else if (value != null && value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)) {
                        Log.i("Device ${DeviceAlias.of(device.address)} unsubscribed from CTS notifications")
                        subscribers.remove(device)
                    }
                    if (responseNeeded) {
                        sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                    }
                } else {
                    if (responseNeeded) {
                        sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                    }
                }
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                if (!run.isCurrent) return
                Log.d("CTS onConnectionStateChange: device=${DeviceAlias.of(device.address)}, newState=$newState")
                if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                    subscribers.remove(device)
                }
            }
        }

        @SuppressLint("MissingPermission")
        private fun sendResponse(
            device: BluetoothDevice,
            requestId: Int,
            status: Int,
            offset: Int,
            value: ByteArray?
        ) {
            try {
                server?.sendResponse(device, requestId, status, offset, value)
            } catch (t: Throwable) {
                Log.w(t, "Failed to send GATT server response to ${DeviceAlias.of(device.address)}")
            }
        }

        /** False when there is no server, or it did not take the service. */
        @SuppressLint("MissingPermission")
        fun open(manager: BluetoothManager): Boolean = try {
            val opened = manager.openGattServer(context, callback)
            if (opened == null) {
                Log.w("openGattServer returned null")
                false
            } else {
                server = opened
                register()
                // Before the service: an immediate failure has to have something to close.
                run.opened(this)
                opened.addService(service).also { if (!it) Log.w("The CTS service was refused") }
            }
        } catch (t: Throwable) {
            Log.e(t, "Failed to open BluetoothGattServer for CTS")
            false
        }

        private fun register() {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            try {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            } catch (t: Throwable) {
                Log.w(t, "Failed to register the CTS broadcast receiver")
            }
        }

        @SuppressLint("MissingPermission")
        fun close() {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // It was never registered.
            }
            subscribers.clear()
            try {
                server?.removeService(service)
            } catch (t: Throwable) {
                Log.w(t, "Error removing the CTS service")
            }
            try {
                server?.close()
            } catch (t: Throwable) {
                Log.w(t, "Error closing CTS GATT server")
            }
            Log.i("CTS GATT server stopped")
        }

        @SuppressLint("MissingPermission")
        fun notify(adjustReason: Byte) {
            val server = server ?: return
            val char = service.getCharacteristic(SabGattUuids.CHAR_CTS_CURRENT_TIME) ?: return
            val payload = CtsData.buildCurrentTimePayload(adjustReason = adjustReason)

            for (device in subscribers) {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        server.notifyCharacteristicChanged(device, char, false, payload)
                    } else {
                        @Suppress("DEPRECATION")
                        char.value = payload
                        @Suppress("DEPRECATION")
                        server.notifyCharacteristicChanged(device, char, false)
                    }
                } catch (t: Throwable) {
                    Log.w(t, "Failed to notify CTS time update to ${DeviceAlias.of(device.address)}")
                }
            }
        }
    }

    private fun clockService(): BluetoothGattService {
        val service = BluetoothGattService(
            SabGattUuids.SERVICE_CTS,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )

        val currentTimeChar = BluetoothGattCharacteristic(
            SabGattUuids.CHAR_CTS_CURRENT_TIME,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        val cccd = BluetoothGattDescriptor(
            SabGattUuids.DESCRIPTOR_CCCD,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        currentTimeChar.addDescriptor(cccd)
        service.addCharacteristic(currentTimeChar)

        // Local Time Information Characteristic (0x2A0F - Read)
        val localTimeChar = BluetoothGattCharacteristic(
            SabGattUuids.CHAR_CTS_LOCAL_TIME_INFO,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        service.addCharacteristic(localTimeChar)
        return service
    }

    @Synchronized
    override fun start(): Boolean {
        val run = lifecycle.begin()
        if (run == null) {
            Log.d("CTS GATT server already running")
            return true
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        if (manager == null) Log.w("BluetoothManager not available, cannot start CTS server")
        if (manager == null || !Serving(run).open(manager)) {
            run.settle(false)
            return false
        }
        Log.i("CTS GATT server opened, waiting for its service")
        return true
    }

    @Synchronized
    override fun stop() = lifecycle.end()

    override suspend fun awaitReady(timeout: Duration): Boolean = lifecycle.await(timeout)

    override fun isRunning(): Boolean = lifecycle.server != null

    override fun notifyTimeUpdated() {
        lifecycle.server?.notify(CtsBroadcast.MANUAL_UPDATE)
    }
}
