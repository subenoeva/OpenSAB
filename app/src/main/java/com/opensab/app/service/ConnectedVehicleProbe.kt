package com.opensab.app.service

import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Looks once, as the process begins, for a motorcycle that is already there: Android announces a link
 * when it comes up and never again, so a process that died with one would wait for a broadcast that
 * is not coming.
 *
 * It never takes the place of an order somebody gave: [connect] asks for a session only if nothing
 * else has. Only having told the rider, or a failure to look, leaves it able to act again.
 */
class ConnectedVehicleProbe(
    private val facts: suspend () -> Facts,
    private val recordLinked: (String) -> Unit,
    /** False when another connection is already on its way. */
    private val connect: (String) -> Boolean,
    private val notifyResumable: (String) -> Unit,
) {
    data class Facts(
        val autoConnect: Boolean,
        /** The permission is there and Bluetooth is on. */
        val canConnect: Boolean,
        /** Only a shortcut: while a session pairs its state does not say so yet. */
        val busy: Boolean,
        val marker: SessionMarker?,
        val knownMacs: Set<String>,
        val bondedMacs: Set<String>,
        val linkedMacs: Set<String>,
        val visible: Boolean,
        val canDrawOverlays: Boolean,
        val nowMillis: Long,
    )

    sealed interface Decision {
        data object Nothing : Decision
        data class Connect(val macAddress: String) : Decision

        /** Android would not let a session start from here with a microphone. */
        data class Notify(val macAddress: String) : Decision
    }

    private val mutex = Mutex()
    private var spent = false

    suspend fun run() = mutex.withLock {
        if (spent) return@withLock
        try {
            val found = facts()
            found.linkedMacs.forEach(recordLinked)
            when (val decision = decide(found)) {
                Decision.Nothing -> spent = true
                is Decision.Connect -> {
                    spent = true
                    val asked = connect(decision.macAddress)
                    Log.i("The process began with %s to resume, asked for it: %s", DeviceAlias.of(decision.macAddress), asked)
                }
                is Decision.Notify -> notifyResumable(decision.macAddress)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(failure, "Could not resume the motorcycle that was already there")
        }
    }

    companion object {
        fun decide(facts: Facts): Decision {
            if (!facts.autoConnect || !facts.canConnect || facts.busy) return Decision.Nothing
            val cutShort = facts.marker?.takeIf { it.diedAlive(facts.nowMillis) }?.macAddress?.uppercase()
            val closed = facts.marker?.takeIf { it.closedOnPurpose(facts.nowMillis) }?.macAddress?.uppercase()
            val eligible = facts.knownMacs.uppercase() intersect facts.bondedMacs.uppercase()
            val chosen = (facts.linkedMacs.uppercase() + setOfNotNull(cutShort))
                .filter { it in eligible && it != closed }
                .minWithOrNull(compareBy({ it != cutShort }, { it }))
                ?: return Decision.Nothing
            return if (facts.visible || facts.canDrawOverlays) Decision.Connect(chosen) else Decision.Notify(chosen)
        }

        private fun Set<String>.uppercase(): Set<String> = mapTo(mutableSetOf()) { it.uppercase() }
    }
}
