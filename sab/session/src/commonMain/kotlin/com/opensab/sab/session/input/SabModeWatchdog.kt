package com.opensab.sab.session.input

import com.opensab.logging.Log
import com.opensab.sab.protocol.input.DashboardMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlin.time.Duration

/**
 * Reports that the cluster never handed the screen over after a REQUEST_SAB_MODE.
 *
 * Sole owner of the "did the BTU grant SAB_MODE?" question. It observes and reports; the mode
 * itself belongs to the FunctionNotification collector in [DefaultInputDispatcher] and is never
 * written here. A grant seen at any point of the wait settles it: a rider who goes back to HU_MODE
 * afterwards was granted the screen.
 *
 * Exists because the Receipt of the 0x0A only acknowledges the command: a session where the BTU
 * acknowledges every frame and the cluster still paints the native tachometer is otherwise
 * indistinguishable, in the logs, from a session that works.
 */
class SabModeWatchdog(
    /**
     * The rider's patience. Read at each [start]: a change applies to the next request, never to a
     * wait already running. This class is its only reader.
     */
    private val timeout: suspend () -> Duration
) {

    constructor(timeout: Duration) : this({ timeout })

    fun start(
        mode: StateFlow<DashboardMode>,
        scope: CoroutineScope,
        hasGranted: () -> Boolean = { false },
        onNotGranted: () -> Unit
    ): Job = watch(mode, scope, opening = null, hasGranted, onNotGranted)

    /**
     * The same for a session whose [opening] can outlast the rider's patience: while the screen is still
     * being asked for it is too soon to say that it was not granted. The verdict takes both, the patience
     * and the end of [opening], so it never comes earlier than the rider chose.
     */
    fun start(
        mode: StateFlow<DashboardMode>,
        scope: CoroutineScope,
        opening: Job,
        hasGranted: () -> Boolean = { false },
        onNotGranted: () -> Unit
    ): Job = watch(mode, scope, opening, hasGranted, onNotGranted)

    private fun watch(
        mode: StateFlow<DashboardMode>,
        scope: CoroutineScope,
        opening: Job?,
        hasGranted: () -> Boolean,
        onNotGranted: () -> Unit
    ): Job = scope.launch {
        val wait = timeout()
        if (!isGrantedWithin(wait, mode, opening) && !hasGranted()) {
            Log.w(
                "BTU has NOT granted SAB_MODE at least %d ms after REQUEST_SAB_MODE: no 0x09 notification, cluster still owns the screen",
                wait.inWholeMilliseconds
            )
            Log.i(
                "Hint, not a diagnosis: a d-pad press on the handlebar has made the cluster hand over before; " +
                    "it may be holding the screen for a warning of its own, which the protocol cannot read"
            )
            onNotGranted()
        }
    }

    /** `select` leaves the loser running, and [mode] may never speak again: each one is ended here. */
    private suspend fun isGrantedWithin(wait: Duration, mode: StateFlow<DashboardMode>, opening: Job?): Boolean =
        coroutineScope {
            val grant = launch { mode.first { it == DashboardMode.SAB_MODE } }
            val verdict = launch {
                delay(wait)
                opening?.join()
            }
            try {
                select {
                    grant.onJoin { true }
                    verdict.onJoin { false }
                }
            } finally {
                grant.cancel()
                verdict.cancel()
            }
        }
}
