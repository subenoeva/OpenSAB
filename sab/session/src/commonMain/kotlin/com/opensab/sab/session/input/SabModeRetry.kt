package com.opensab.sab.session.input

import com.opensab.logging.Log
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What is tried with a cluster that is slow to hand over. All of it is off here: whoever opens the
 * session says what the rider chose. Read once per session, at open.
 */
data class SabModeFallbacks(
    /** Every HU_MODE notification before the first grant writes REQUEST_SAB_MODE again. */
    val rerequestOnHuMode: Boolean = false,
    /** Once the opening is over the engine projects as if the grant had arrived. */
    val projectWithoutGrant: Boolean = false,
    /** Whether the cluster is given something to show before it is asked for the screen. */
    val welcome: WelcomePolicy = WelcomePolicy.OFF
)

/**
 * Asks for SAB_MODE until the cluster grants it or the opening window closes.
 *
 * Sole owner of every REQUEST_SAB_MODE written before the first grant of a session: the opening
 * one, the one at [timeout], and, with [SabModeFallbacks.rerequestOnHuMode], one per HU_MODE
 * notification in between. After the first grant, or once the window has closed, it writes nothing:
 * returning to HU_MODE is the rider's call and is never re-requested. The handover button is the
 * rider asking, and belongs to `ClusterHandoverCoordinator`.
 *
 * The window is a 5 s `timeout` on the mode stream that writes
 * REQUEST_SAB_MODE again and then stops listening. [spacing] bounds the re-requests: without a
 * rate limit, a BTU that answered each request with a HU_MODE would be asked once per round
 * trip. The first HU_MODE is answered at once, the next ones no closer than [spacing].
 *
 * It also decides when the cluster is greeted, because a welcome only ever goes right before a request:
 * see [WelcomePolicy]. With one to send, the request at [timeout] is followed by a second window as
 * long as the first, which waits for the grant and answers no HU_MODE.
 */
class SabModeRetry(
    private val timeout: Duration = 5.seconds,
    private val spacing: Duration = 1.seconds
) {

    private val openWindows = MutableStateFlow(0)

    /** True through the opening request, retries and final fallback, including in-flight writes. */
    val isWindowOpen: Boolean get() = openWindows.value > 0

    /** [isWindowOpen] as it changes, for whoever has to stay quiet until the opening is over. */
    val windowOpen: Flow<Boolean> = openWindows.map { it > 0 }.distinctUntilChanged()

    private enum class Outcome { GRANTED, TIMED_OUT, HU_MODE, SPACED }

    /**
     * Writes the opening request before returning, and leaves the rest of the window running on
     * [scope].
     *
     * @param mode the cluster's mode as state; a SAB_MODE in it closes the window.
     * @param modeNotifications every mode notification as it arrives, repeats included: [mode]
     *   conflates a HU_MODE delivered on top of HU_MODE, which is exactly the one that matters here.
     * @param welcome writes the welcome and waits for its answer. Null greets nobody, whatever the
     *   policy says. If it fails the screen is asked for all the same.
     * @param assumeGranted called once, when the last window closes, and only with
     *   [SabModeFallbacks.projectWithoutGrant].
     */
    suspend fun requestUntilGranted(
        mode: StateFlow<DashboardMode>,
        modeNotifications: Flow<DashboardMode>,
        scope: CoroutineScope,
        fallbacks: SabModeFallbacks,
        request: suspend () -> Unit,
        hasGranted: () -> Boolean = { false },
        welcome: (suspend () -> Unit)? = null,
        assumeGranted: () -> Unit
    ): Job {
        openWindows.update { it + 1 }
        val huModeSeen = Channel<Unit>(Channel.CONFLATED)
        val granted = MutableStateFlow(hasGranted() || mode.value == DashboardMode.SAB_MODE)
        val listener = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            modeNotifications.collect { notified ->
                when (notified) {
                    DashboardMode.SAB_MODE -> granted.value = true
                    DashboardMode.HU_MODE -> if (fallbacks.rerequestOnHuMode && !granted.value) {
                        huModeSeen.trySend(Unit)
                    }
                }
            }
        }

        val isGranted = { granted.value || hasGranted() || mode.value == DashboardMode.SAB_MODE }
        val greet = welcome.takeIf { fallbacks.welcome != WelcomePolicy.OFF }
        val greetAndRequest: suspend () -> Unit =
            if (greet == null) request else suspend { greetAndRequest(greet, request, isGranted) }
        val requestInWindow = if (fallbacks.welcome == WelcomePolicy.BEFORE_REQUEST) greetAndRequest else request

        try {
            // A cluster that has already granted is not greeted, and gets the request it always got.
            if (isGranted()) request() else requestInWindow()
        } catch (failure: Throwable) {
            listener.cancel()
            openWindows.update { it - 1 }
            throw failure
        }

        return scope.launch {
            val outcome = awaitGrantOrTimeout(mode, huModeSeen, granted, isGranted, requestInWindow)
            if (outcome == Outcome.TIMED_OUT && !isGranted()) {
                Log.w("No 0x09 %d ms after REQUEST_SAB_MODE: requesting SAB_MODE once more", timeout.inWholeMilliseconds)
                greetAndRequest()
                val isGrantedLate = greet != null && awaitGrant(mode, granted)
                if (fallbacks.projectWithoutGrant && !isGrantedLate && !granted.value && !hasGranted()) {
                    assumeGranted()
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                listener.cancel()
                openWindows.update { it - 1 }
            }
        }
    }

    /** The only place that writes a welcome. A grant from before it or during it leaves nothing to ask for. */
    private suspend fun greetAndRequest(
        greet: suspend () -> Unit,
        request: suspend () -> Unit,
        isGranted: () -> Boolean
    ) {
        if (isGranted()) return
        runCatchingCancellable { greet() }.onFailure { failure ->
            Log.w(failure, "The cluster did not take the welcome; requesting SAB_MODE anyway")
        }
        if (isGranted()) Log.i("SAB_MODE granted during the welcome: not requesting it") else request()
    }

    /** The second window. [granted] too, because a grant undone at once can be missing from [mode]. */
    private suspend fun awaitGrant(mode: StateFlow<DashboardMode>, granted: StateFlow<Boolean>): Boolean =
        withTimeoutOrNull(timeout) {
            merge(mode.map { it == DashboardMode.SAB_MODE }, granted).first { it }
        } ?: false

    /**
     * One coroutine decides everything, so a request is never cancelled half-written and never
     * overlaps another. `select` is biased towards its first clause: a grant beats the timeout, and
     * the timeout beats a pending HU_MODE.
     */
    private suspend fun awaitGrantOrTimeout(
        mode: StateFlow<DashboardMode>,
        huModeSeen: Channel<Unit>,
        granted: StateFlow<Boolean>,
        isGranted: () -> Boolean,
        request: suspend () -> Unit
    ): Outcome = coroutineScope {
        val grant = launch { mode.first { it == DashboardMode.SAB_MODE } }
        val deadline = launch { delay(timeout) }
        var spaced: Job? = null

        var outcome: Outcome
        while (true) {
            val waitingForSpacing = spaced?.takeIf { it.isActive }
            outcome = select {
                grant.onJoin { Outcome.GRANTED }
                deadline.onJoin { Outcome.TIMED_OUT }
                if (waitingForSpacing != null) {
                    waitingForSpacing.onJoin { Outcome.SPACED }
                } else {
                    huModeSeen.onReceive { Outcome.HU_MODE }
                }
            }
            when (outcome) {
                Outcome.GRANTED, Outcome.TIMED_OUT -> break
                Outcome.SPACED -> continue
                Outcome.HU_MODE -> {
                    // Not [granted] alone: its collector may still be behind a grant everybody else knows of.
                    if (isGranted()) {
                        outcome = Outcome.GRANTED
                        break
                    }
                    Log.i("HU_MODE notified before the first grant: requesting SAB_MODE again")
                    spaced = launch { delay(spacing) }
                    request()
                    if (isGranted()) {
                        outcome = Outcome.GRANTED
                        break
                    }
                }
            }
        }
        grant.cancel()
        deadline.cancel()
        spaced?.cancel()
        // [mode] is state: a grant the rider undid at once can be gone before `first` looks.
        if (granted.value) Outcome.GRANTED else outcome
    }
}
