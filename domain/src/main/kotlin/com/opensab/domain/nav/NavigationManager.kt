package com.opensab.domain.nav

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.opensab.logging.Log

interface NavigationManager {

    val currentInstruction: StateFlow<NavInstruction?>

    /**
     * Starts the one thing this adapter owns: the instruction flow that the navigation page reads
     * and that the cluster lights the NAVIGATION bit from (`NavigationIndicator`).
     *
     * It writes no frames. Guidance reaches the cluster as the page the rider mounted, redrawn
     * through `PageProvider.invalidations` — the base screen has one owner, and it is the engine.
     */
    fun start(scope: CoroutineScope)
    fun stop()

    fun repeatManeuver()

    /** Whether [stopGuidance] has something to stop: OpenSAB's own route, or an app that offers a button for it. */
    val canStopGuidance: StateFlow<Boolean>

    /**
     * Ends the guidance in [currentInstruction], and only that one: an app by its own button, OpenSAB's
     * route by letting go of it. The instruction stays until whoever gives it says that it is over.
     *
     * @return false when there was nothing to stop or it could not be done.
     */
    fun stopGuidance(): Boolean
}

/** Guidance OpenSAB works out itself. [NavigationManager] starts and stops it with the session. */
interface OwnRouteGuidance {
    val instruction: StateFlow<NavInstruction?>
    fun start(scope: CoroutineScope)
    fun stop()

    /**
     * Lets go of the route, which does not come back with the next session. Once called it finishes,
     * even if the caller is cancelled.
     */
    suspend fun clear()

    object None : OwnRouteGuidance {
        override val instruction: StateFlow<NavInstruction?> = MutableStateFlow(null)
        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit
        override suspend fun clear() = Unit
    }
}

/**
 * Sole writer of [currentInstruction]: only the two collectors started in [start] set it, and
 * [stop] clears it. A navigation app that is guiding always wins over [ownRoute], which shows only
 * while there is no such guidance.
 *
 * A notification can outlive the guidance behind it, so an app that posts nothing for
 * [APP_SILENT_MILLIS] stops holding [ownRoute] back until it posts again. With no route to show, its
 * last maneuver stays. An instruction already that old when it arrives is not shown at all.
 *
 * @param notifications one instance per graph, built by `NotificationModule`.
 * @param wallClock the clock of [NavInstruction.timestamp].
 */
class DefaultNavigationManager(
    private val notifications: NavigationNotificationBus,
    private val ownRoute: OwnRouteGuidance = OwnRouteGuidance.None,
    private val wallClock: () -> Long = System::currentTimeMillis
) : NavigationManager {

    private val _currentInstruction = MutableStateFlow<NavInstruction?>(null)
    override val currentInstruction: StateFlow<NavInstruction?> = _currentInstruction.asStateFlow()

    private val _canStopGuidance = MutableStateFlow(false)
    override val canStopGuidance: StateFlow<Boolean> = _canStopGuidance.asStateFlow()

    private var session: CoroutineScope? = null
    private var busJob: Job? = null
    private var ownRouteJob: Job? = null

    /** Guards [fromApp] together with the choice made from it: the two collectors may run in parallel. */
    private val choice = Any()
    private var fromApp: NavInstruction? = null

    override fun start(scope: CoroutineScope) {
        Log.i("Starting NavigationManager service")

        session = scope
        busJob?.cancel()
        ownRouteJob?.cancel()
        busJob = scope.launch {
            notifications.instructions.collectLatest { instruction ->
                Log.d("Navigation instruction updated: ${instruction?.maneuver}")
                val current = instruction?.takeUnless(::isSilent)
                choose { fromApp = current }
                if (current != null) {
                    delay(APP_SILENT_MILLIS - age(current))
                    choose()
                }
            }
        }
        ownRoute.start(scope)
        ownRouteJob = scope.launch {
            ownRoute.instruction.collect { choose() }
        }
    }

    override fun stop() {
        session = null
        busJob?.cancel()
        busJob = null
        ownRouteJob?.cancel()
        ownRouteJob = null
        ownRoute.stop()
        synchronized(choice) {
            fromApp = null
            _currentInstruction.value = null
            _canStopGuidance.value = false
        }
    }

    private inline fun choose(update: () -> Unit = {}) = synchronized(choice) {
        update()
        val route = ownRoute.instruction.value
        val shown = fromApp?.takeUnless { route != null && isSilent(it) } ?: route
        _currentInstruction.value = shown
        _canStopGuidance.value = shown != null && (shown.fromOwnRoute || stopOf(shown) != null)
    }

    /** The bus may already hold the button of another app, whose instruction has not been collected yet. */
    private fun stopOf(instruction: NavInstruction): GuidanceStop? =
        notifications.stop.value?.takeIf { it.sourcePackage == instruction.sourcePackage }

    override fun stopGuidance(): Boolean {
        val shown = _currentInstruction.value ?: return false
        if (!shown.fromOwnRoute) return stopOf(shown)?.send() ?: false
        val scope = session ?: return false
        Log.i("The rider stops following the route")
        // Undispatched: a session that closes right after the press would cancel it before it began.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { ownRoute.clear() }
        return true
    }

    /** Never negative: a clock set back must not keep an old maneuver young for longer. */
    private fun age(instruction: NavInstruction): Long = (wallClock() - instruction.timestamp).coerceAtLeast(0)

    private fun isSilent(instruction: NavInstruction): Boolean = age(instruction) >= APP_SILENT_MILLIS

    override fun repeatManeuver() {
        Log.i("Repeating navigation maneuver: %s", _currentInstruction.value?.maneuver)
    }

    companion object {
        /** Long enough for a stop or a stretch with nothing to announce. */
        const val APP_SILENT_MILLIS = 5 * 60_000L
    }
}
