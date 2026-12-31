package com.opensab.sab.session

import com.opensab.sab.session.ble.GattTransport
import kotlin.time.Duration

/**
 * Opens the BLE link to a motorcycle, without the controller ever seeing `GattTransportFactory`.
 * `:app` adapts it with `GattTransportFactory::connect`.
 */
fun interface LinkOpener {
    suspend fun open(macAddress: String): Result<GattTransport>

    /**
     * Waits for a motorcycle that was just lost to come back. [window] limits the wait for the link
     * alone, not what is left to do with it. [onLinked] is called once, as soon as there is a link and on
     * any thread; an opener that cannot tell just returns.
     */
    suspend fun reopen(macAddress: String, window: Duration, onLinked: () -> Unit): Result<GattTransport> = open(macAddress)
}
