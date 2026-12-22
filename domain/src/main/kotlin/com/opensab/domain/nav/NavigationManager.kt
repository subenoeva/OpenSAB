package com.opensab.domain.nav

import kotlinx.coroutines.CoroutineScope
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
}

/** Guidance OpenSAB works out itself. [NavigationManager] starts and stops it with the session. */
interface OwnRouteGuidance {
    val instruction: StateFlow<NavInstruction?>
    fun start(scope: CoroutineScope)
    fun stop()

    object None : OwnRouteGuidance {
        override val instruction: StateFlow<NavInstruction?> = MutableStateFlow(null)
        override fun start(scope: CoroutineScope) = Unit
        override fun stop() = Unit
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

    private var busJob: Job? = null
    private var ownRouteJob: Job? = null

    /** Guards [fromApp] together with the choice made from it: the two collectors may run in parallel. */
    private val choice = Any()
    private var fromApp: NavInstruction? = null

    override fun start(scope: CoroutineScope) {
        Log.i("Starting NavigationManager service")

        busJob?.cancel()
        ownRouteJob?.cancel()
        busJob = scope.launch {
            notifications.instructions.collectLatest { instruction ->
                Log.d("Navigation instruction updated: $instruction")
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
        busJob?.cancel()
        busJob = null
        ownRouteJob?.cancel()
        ownRouteJob = null
        ownRoute.stop()
        synchronized(choice) {
            fromApp = null
            _currentInstruction.value = null
        }
    }

    private inline fun choose(update: () -> Unit = {}) = synchronized(choice) {
        update()
        val route = ownRoute.instruction.value
        _currentInstruction.value = fromApp?.takeUnless { route != null && isSilent(it) } ?: route
    }

    /** Never negative: a clock set back must not keep an old maneuver young for longer. */
    private fun age(instruction: NavInstruction): Long = (wallClock() - instruction.timestamp).coerceAtLeast(0)

    private fun isSilent(instruction: NavInstruction): Boolean = age(instruction) >= APP_SILENT_MILLIS

    override fun repeatManeuver() {
        // The points of the rider's own route stay out of the log.
        val current = _currentInstruction.value
        Log.i("Repeating navigation maneuver: %s", if (current?.fromOwnRoute == true) "own route" else current)
    }

    companion object {
        /** Long enough for a stop or a stretch with nothing to announce. */
        const val APP_SILENT_MILLIS = 5 * 60_000L
    }
}
