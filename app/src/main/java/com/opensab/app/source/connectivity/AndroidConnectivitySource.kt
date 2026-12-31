package com.opensab.app.source.connectivity

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.opensab.domain.connectivity.ConnectivitySource
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The default network of the phone, as the system tells it. */
interface DefaultNetwork {
    /** Tells every change until closed, on any thread and maybe before this returns. Throws if refused. */
    fun register(onChange: (Boolean) -> Unit): AutoCloseable

    fun isValidatedNow(): Boolean
}

/**
 * Whether there is a network, observed only while somebody looks at it.
 *
 * The system says nothing to who registers with no network at all, so the state has to be read too. It
 * is read **after** registering, or a loss between the two would never be told, and only while nothing
 * has been told: a callback is always newer than what is read. Registering is not done when it returns,
 * so a loss just before the system takes it is told to nobody: hence the second look after [recheck].
 */
class ObservedConnectivity(
    scope: CoroutineScope,
    network: DefaultNetwork,
    recheck: Duration = 1.seconds
) : ConnectivitySource {

    override val isOnline: StateFlow<Boolean> = callbackFlow {
        // Held through each reading and what it sends, so that a callback waits and has the last word.
        val lock = Any()
        var heard = false
        var closed = false

        val registration = try {
            network.register { online ->
                synchronized(lock) {
                    if (!closed) {
                        heard = true
                        trySend(online)
                    }
                }
            }
        } catch (refused: RuntimeException) {
            Log.w(refused, "The network cannot be observed: taken as online")
            trySend(true)
            null
        }

        fun look() = synchronized(lock) {
            if (heard || closed) return@synchronized
            val online = try {
                network.isValidatedNow()
            } catch (refused: RuntimeException) {
                Log.w(refused, "The network cannot be read: taken as online")
                true
            }
            if (!heard) trySend(online)
        }

        if (registration != null) {
            look()
            launch {
                delay(recheck)
                look()
            }
        }

        awaitClose {
            synchronized(lock) { closed = true }
            try {
                registration?.close()
            } catch (failure: RuntimeException) {
                Log.w(failure, "Could not stop observing the network")
            }
        }
    }
        .conflate()
        .stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), true)
}

/** A network counts once the system has checked that it reaches the internet. */
class AndroidDefaultNetwork(private val connectivity: ConnectivityManager) : DefaultNetwork {

    override fun register(onChange: (Boolean) -> Unit): AutoCloseable {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                onChange(networkCapabilities.isValidated)

            override fun onLost(network: Network) = onChange(false)
        }
        connectivity.registerDefaultNetworkCallback(callback)
        return AutoCloseable { connectivity.unregisterNetworkCallback(callback) }
    }

    override fun isValidatedNow(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.isValidated == true

    private val NetworkCapabilities.isValidated: Boolean
        get() = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
