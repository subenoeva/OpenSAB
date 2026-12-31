package com.opensab.sab.session.ble.cts

import kotlin.time.Duration

/**
 * Controller interface for Android BluetoothGattServer hosting Current Time Service (CTS 0x1805).
 */
interface CtsServer {
    fun start(): Boolean

    /** Waits for the service of the last [start] to be there, for [timeout] at most. False if it is not. */
    suspend fun awaitReady(timeout: Duration): Boolean = true

    fun stop()
    fun isRunning(): Boolean
    fun notifyTimeUpdated()
}
