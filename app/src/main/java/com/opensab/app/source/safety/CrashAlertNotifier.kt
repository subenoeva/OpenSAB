package com.opensab.app.source.safety

import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * **Owner of the crash notifications**: the one that counts down and cancels, and the one that says
 * how a real alert ended. Started once by the application on [scope], so it follows an alert with or
 * without a motorcycle.
 *
 * It decides nothing about the alert. Dismissing the notification does not cancel it, and the next
 * tick shows it again. Every Android call goes through [poster], so these rules run in JVM tests.
 *
 * **The alert is either in front of the rider or in a notification.** Android draws an urgent one over
 * the screen that already shows the alert, its Cancel included, and has no way to post it undrawn. So
 * there is none while one of [screens] says that it is in front with this alert drawn, and there is one
 * as soon as none does. Whatever is not known for certain has its notification.
 */
class CrashAlertNotifier(
    private val alert: StateFlow<AlertSnapshot>,
    private val screens: StateFlow<Map<Any, AlertRunId?>>,
    private val poster: Poster,
    private val scope: CoroutineScope,
) {
    /** The Android side. Implemented only by [AndroidCrashAlertPoster]. */
    interface Poster {
        fun createChannel()

        /** Whether the rider would see a notification of this channel. */
        fun canPost(): Boolean

        /**
         * Shows or updates the live alert, with Cancel while it can be cancelled. [again] is for an alert
         * that was already announced and comes back: as urgent as the first time, and without a sound.
         */
        fun showAlert(alert: AlertSnapshot, again: Boolean)
        fun clearAlert()

        /** Leaves the outcome of a real alert, which outlives it. [quietly] is for one the rider is seeing. */
        fun showResult(state: CrashAlertState, quietly: Boolean)

        /** The way to Cancel when notifications are blocked. The system may refuse it. */
        fun openAlertScreen()
    }

    private var shownRun: AlertRunId? = null
    private var firstOfRun: AlertSnapshot? = null
    private var seenOnce = false
    private var screenTried = false
    private var screenTriedInRetries = false

    /** An earlier process may have left one. */
    private var maybeUp = true
    private var announced = false
    private var again = false
    private var resultLeft: CrashAlertState? = null
    private var resultSaid: CrashAlertState? = null

    fun start() {
        scope.launch {
            contained { poster.createChannel() }
            combine(alert, screens, ::Pair).collect { (alert, screens) -> contained { show(alert, seenIn(screens, alert.state)) } }
        }
    }

    /**
     * What each window shows. One that is turning still counts, but not when the time to cancel may run
     * out before another takes over: the last seconds, or a retry, whose end is not known here.
     */
    private fun seenIn(screens: Map<Any, AlertRunId?>, state: CrashAlertState): Collection<AlertRunId?> {
        val mayRunOut = state is CrashAlertState.SosRetryPending ||
            state is CrashAlertState.Countdown && state.secondsRemaining <= LAST_SECONDS
        return if (mayRunOut) screens.filterKeys { it !is CrashAlertScreens.Turning }.values else screens.values
    }

    private fun show(alert: AlertSnapshot, drawn: Collection<AlertRunId?>) {
        if (alert.runId != shownRun) startOver(alert)
        val inFront = alert.runId != null && alert.runId in drawn
        when (val state = alert.state) {
            CrashAlertState.Idle -> clear()
            is CrashAlertState.Countdown, CrashAlertState.SosSending, CrashAlertState.SosRetryPending ->
                follow(alert, inFront, drawn)
            is CrashAlertState.SosSent -> if (state.isSimulation) follow(alert, inFront, drawn) else finish(state, inFront)
            CrashAlertState.SosFailed, CrashAlertState.SosUnconfirmed -> finish(state, inFront)
        }
    }

    /**
     * One alert can follow another without an Idle in between. Updating the notification of the
     * first would make no sound and open no screen, so the next one starts from a clean slate.
     */
    private fun startOver(alert: AlertSnapshot) {
        val replacesAnother = shownRun != null && alert.runId != null
        shownRun = alert.runId
        firstOfRun = alert
        seenOnce = false
        screenTried = false
        screenTriedInRetries = false
        announced = false
        resultLeft = null
        resultSaid = null
        if (replacesAnother) clear()
    }

    private fun follow(alert: AlertSnapshot, inFront: Boolean, drawn: Collection<AlertRunId?>) {
        if (inFront) {
            seenOnce = true
            return clear()
        }
        // The alert has just begun and a window is about to draw it. The next second does not wait.
        if (!announced && !seenOnce && alert == firstOfRun && drawn.isNotEmpty()) return
        if (alert.state.isCancellable) openScreenIfNotificationsAreBlocked(alert.state)
        if (!maybeUp) again = announced
        maybeUp = true
        poster.showAlert(alert, again)
        announced = true
    }

    private fun finish(state: CrashAlertState, inFront: Boolean) {
        if (inFront) {
            if (resultLeft != state && resultSaid != state) poster.showResult(state, quietly = true)
            resultLeft = state
        } else if (resultSaid != state) {
            poster.showResult(state, quietly = false)
            resultSaid = state
        }
        clear()
    }

    private fun clear() {
        if (!maybeUp) return
        poster.clearAlert()
        maybeUp = false
    }

    /**
     * Once in the countdown and once in the retries, which come later: Android may have refused the first
     * without a word, or the rider may have left the screen it opened.
     */
    private fun openScreenIfNotificationsAreBlocked(state: CrashAlertState) {
        val retrying = state is CrashAlertState.SosRetryPending
        if ((if (retrying) screenTriedInRetries else screenTried) || poster.canPost()) return
        if (retrying) screenTriedInRetries = true else screenTried = true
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

    private companion object {
        const val LAST_SECONDS = 5
    }
}
