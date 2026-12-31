package com.opensab.cluster.safety

import com.opensab.logging.Log

/**
 * Keeps the processor awake in slices of [sliceMillis], so a lock nobody releases ends on its own.
 * Each [renew] takes the next slice before giving back the one before. Best effort: without a lock the
 * caller carries on. Not thread-safe.
 */
class RenewedWakeLock(
    private val sliceMillis: Long,
    private val nowMillis: () -> Long,
    private val holdAwake: (timeoutMillis: Long) -> AutoCloseable?,
    /** For the log. */
    private val purpose: String = "crash detection",
) {
    private var lease: AutoCloseable? = null
    private var takenAtMillis = 0L
    private var heldBeforeMillis = 0L

    /** For how long there was a lock. A slice that ran out before it was renewed counts until it did. */
    fun heldMillis(): Long = heldBeforeMillis + sinceTaken()

    /** False when there is no lock now. A slice that could not be renewed stays until it runs out. */
    fun renew(): Boolean {
        val next = try {
            holdAwake(sliceMillis)
        } catch (failure: Exception) {
            Log.w(failure, "Could not keep the processor awake for %s", purpose)
            null
        }
        if (next == null) return lease != null && sinceTaken() < sliceMillis
        release()
        lease = next
        takenAtMillis = nowMillis()
        return true
    }

    fun release() {
        val current = lease ?: return
        heldBeforeMillis += sinceTaken()
        lease = null
        try {
            current.close()
        } catch (failure: Exception) {
            Log.w(failure, "Could not release the wake lock of %s", purpose)
        }
    }

    private fun sinceTaken(): Long =
        if (lease == null) 0L else (nowMillis() - takenAtMillis).coerceIn(0L, sliceMillis)
}
