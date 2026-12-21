package com.opensab.app.source.safety

import com.opensab.cluster.safety.CrashAlertState
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * **Owner of the crash notifications**: the one that counts down and cancels, and the one that says
 * how a real alert ended. Started once by the application on [scope], so it follows an alert with or
 * without a motorcycle.
 *
 * It decides nothing about the alert. Dismissing the notification does not cancel it, and the next
 * tick shows it again. Every Android call goes through [poster], so these rules run in JVM tests.
 */
class CrashAlertNotifier(
    private val state: StateFlow<CrashAlertState>,
    private val poster: Poster,
    private val scope: CoroutineScope,
) {
    /** The Android side. Implemented only by [AndroidCrashAlertPoster]. */
    interface Poster {
        fun createChannel()

        /** Whether the rider would see a notification of this channel. */
        fun canPost(): Boolean

        /** Shows or updates the live alert, with Cancel while it can be cancelled. */
        fun showAlert(state: CrashAlertState)
        fun clearAlert()

        /** Leaves the outcome of a real alert, which outlives it. */
        fun showResult(state: CrashAlertState)

        /** The way to Cancel when notifications are blocked. The system may refuse it. */
        fun openAlertScreen()
    }

    private var screenTried = false

    fun start() {
        scope.launch {
            contained { poster.createChannel() }
            state.collect { contained { show(it) } }
        }
    }

    private fun show(state: CrashAlertState) {
        when (state) {
            CrashAlertState.Idle -> {
                screenTried = false
                poster.clearAlert()
            }
            is CrashAlertState.Countdown -> {
                openScreenIfNotificationsAreBlocked()
                poster.showAlert(state)
            }
            CrashAlertState.SosSending, CrashAlertState.SosRetryPending -> poster.showAlert(state)
            is CrashAlertState.SosSent -> if (state.isSimulation) poster.showAlert(state) else finish(state)
            CrashAlertState.SosFailed, CrashAlertState.SosUnconfirmed -> finish(state)
        }
    }

    private fun finish(state: CrashAlertState) {
        poster.showResult(state)
        poster.clearAlert()
    }

    private fun openScreenIfNotificationsAreBlocked() {
        if (screenTried || poster.canPost()) return
        screenTried = true
        Log.w("Notifications are blocked: opening the crash alert screen instead")
        poster.openAlertScreen()
    }

    /** One state that cannot be shown never silences the next ones. */
    private inline fun contained(block: () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(failure, "Crash notification failed")
        }
    }
}
