package com.opensab.sab.session.ble

import com.opensab.logging.Log
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What [GattBringUp] asks of the radio stack. */
interface GattLinkSteps {
    suspend fun connect()
    suspend fun requestMtu(): Result<Int>

    /** Submits and waits for the callback, outside the queue: the bring-up owns the time limit. */
    suspend fun discoverServices()
    fun inventory(): GattInventorySnapshot?
    fun close()
}

/**
 * Takes one GATT link from nothing to ready: connect, MTU, discovery.
 *
 * However it ends short of ready, cancelled included, the GATT is closed and [link] is lost, so the
 * next connection starts clean. The time limits of its own leave as a [BleTimeoutException], never as
 * a cancellation nobody asked for.
 */
class GattBringUp(
    private val link: GattLink,
    private val queue: SerializedGattQueue,
    private val steps: GattLinkSteps,
    /** For the link alone. A recovery gives it what is left of its window. */
    private val connectTimeout: Duration = CONNECT_TIMEOUT,
    /** Called as soon as there is a link, with all the rest still to do. */
    private val onLinked: () -> Unit = {}
) {
    /** The caller has already moved [link] to [BleConnectionState.Connecting]. */
    suspend fun run(): Result<Unit> = try {
        withTimeoutOrNull(connectTimeout) { steps.connect() } ?: throw BleTimeoutException("GATT connect", connectTimeout)
        onLinked()

        requireAlive(link.requestingMtu())
        steps.requestMtu().onFailure { cause ->
            // A short MTU is survivable; a dead link is not, and there is nothing left to continue on.
            if (cause is BleDisconnectedException) throw cause
            Log.w(cause, "MTU negotiation failed; continuing with %d", link.negotiatedMtu)
        }

        requireAlive(link.discoveringServices())
        discoverServices()

        requireAlive(link.ready())
        Result.success(Unit)
    } catch (failure: Throwable) {
        steps.close()
        link.lost()
        if (failure.isCancellationOfTheCaller()) throw failure
        Result.failure(failure)
    }

    /** A refused transition means the link went down in the meantime. */
    private fun requireAlive(accepted: Boolean) {
        if (!accepted) throw BleDisconnectedException()
    }

    /** The stack can lose the callback of a discovery that did finish, so what it found decides. */
    private suspend fun discoverServices() {
        try {
            queue.execute("Service discovery", DISCOVERY_TIMEOUT) { steps.discoverServices() }
        } catch (timeout: BleTimeoutException) {
            val missing = RequiredGattInventory.missingFrom(steps.inventory())
            if (missing.isNotEmpty()) {
                Log.w("Service discovery never finished and %s missing", missing.joinToString())
                throw timeout
            }
            Log.w("Service discovery never reported back, but everything needed is there; going on")
        }
    }

    companion object {
        val CONNECT_TIMEOUT = 15.seconds
        val DISCOVERY_TIMEOUT = 20.seconds
    }
}
