package com.opensab.domain.nav.route

import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.FixFilter
import com.opensab.domain.ride.FixVerdict
import com.opensab.domain.ride.GnssRequest
import com.opensab.domain.ride.RidePositionSource
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

enum class RoutePhase {
    /** No route chosen. */
    NONE,
    WAITING_FOR_BIKE,

    /** The service may not use the location: no permission, or started without the app in sight. */
    LOCATION_NEEDS_APP,

    /** No precise permission, or the GPS is off. */
    GNSS_OFF,
    SEARCHING_GPS,
    FOLLOWING,
    FINISHED,
}

/** What the phone shows about the chosen route. */
data class RouteFollowState(val phase: RoutePhase = RoutePhase.NONE, val routeName: String? = null, val guidance: RouteGuidance? = null)

/**
 * Follows the chosen route while a motorcycle is connected.
 *
 * **Owner of the chosen route, of its progress and of the fixes it asks for.** The progress outlives
 * a session, so stopping for fuel does not start the route over; a new process starts it over and
 * finds the rider on the line. No route chosen means no fix is ever requested.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteNavigator(
    private val store: RouteStore,
    private val positions: RidePositionSource,
    private val locationGranted: StateFlow<Boolean>,
    private val gnssAvailable: StateFlow<Boolean>,
    private val writer: RouteInstructionWriter,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : OwnRouteGuidance {

    /** Compared by identity: choosing the same file again starts it over. */
    private class Active(route: GpxRoute, var done: Boolean = false) {
        val name = route.name
        val follower = RouteFollower.of(route)
        val filter = FixFilter(MAX_ACCURACY_METERS)
    }

    private val active = MutableStateFlow<Active?>(null)
    private val _state = MutableStateFlow(RouteFollowState())
    private val _instruction = MutableStateFlow<NavInstruction?>(null)

    /** One at a time over the store, so a choice and the end of the previous route cannot cross. */
    private val changes = Mutex()
    private var restored = false

    @Volatile
    private var job: Job? = null

    val state: StateFlow<RouteFollowState> = _state.asStateFlow()

    override val instruction: StateFlow<NavInstruction?> = _instruction.asStateFlow()

    override fun start(scope: CoroutineScope) {
        job?.cancel()
        job = scope.launch {
            restore()
            combine(active, locationGranted, gnssAvailable, ::Triple)
                .distinctUntilChanged()
                .collectLatest { (route, granted, gnss) ->
                    when {
                        route == null -> publish(null, RoutePhase.NONE)
                        route.done -> publish(route, RoutePhase.FINISHED)
                        !granted -> publish(route, RoutePhase.LOCATION_NEEDS_APP)
                        !gnss -> publish(route, RoutePhase.GNSS_OFF)
                        else -> follow(route)
                    }
                }
        }
    }

    override fun stop() {
        job?.cancel()
        job = null
        publishIdle()
    }

    /** Brings back the route chosen before the process died. Does nothing the second time. */
    suspend fun restore() = changes.withLock {
        if (restored) return@withLock
        val stored = withContext(io) { store.load()?.let { Active(it, done = store.finished) } }
        restored = true
        if (stored != null) choose(stored)
    }

    /** Follows the route in [input] from now on. A file that cannot be followed changes nothing. */
    suspend fun load(input: InputStream): GpxReadResult = changes.withLock {
        val (result, chosen) = withContext(io) {
            val read = store.save(input)
            read to (read as? GpxReadResult.Success)?.let { Active(it.route) }
        }
        if (chosen != null) {
            restored = true
            choose(chosen)
        }
        result
    }

    suspend fun clear() = changes.withLock {
        withContext(io) { store.clear() }
        restored = true
        choose(null)
    }

    /** Follows the stored route from its start, after it ended. */
    suspend fun followAgain() = changes.withLock {
        val again = withContext(io) {
            store.finished = false
            store.load()?.let { Active(it) }
        }
        if (again != null) choose(again)
    }

    private fun choose(route: Active?) {
        active.value = route
        if (job == null) publishIdle()
    }

    private suspend fun follow(route: Active) {
        publish(route, RoutePhase.SEARCHING_GPS, instruction = writer.searching())
        Log.i("Following a GPX route")
        positions.fixes(REQUEST)
            .mapNotNull { fix -> guide(route, fix) }
            .transformWhile { guidance ->
                emit(guidance)
                guidance.status != RouteStatus.FINISHED
            }
            .collectLatest { guidance ->
                val finished = guidance.status == RouteStatus.FINISHED
                route.done = finished
                publish(route, if (finished) RoutePhase.FINISHED else RoutePhase.FOLLOWING, guidance, writer.write(guidance))
                if (finished) return@collectLatest
                delay(SIGNAL_LOST_MILLIS)
                publish(route, RoutePhase.SEARCHING_GPS, instruction = writer.searching())
            }
        if (!route.done) return
        Log.i("GPX route finished")
        changes.withLock {
            // Another route chosen meanwhile owns the store now.
            if (active.value === route) withContext(io) { markFinished() }
        }
        delay(FINISHED_MILLIS)
        publish(route, RoutePhase.FINISHED)
    }

    /** Losing the mark only means following the route again after a restart. */
    private fun markFinished() = try {
        store.finished = true
    } catch (e: IOException) {
        Log.w(e, "Could not mark the GPX route as finished")
    }

    private fun guide(route: Active, fix: Fix): RouteGuidance? =
        if (route.filter.accept(fix) == FixVerdict.ACCEPTED) route.follower.onFix(fix) else null

    private fun publish(
        route: Active?,
        phase: RoutePhase,
        guidance: RouteGuidance? = null,
        instruction: NavInstruction? = null,
    ) {
        _state.value = RouteFollowState(phase, route?.name, guidance)
        _instruction.value = instruction
    }

    private fun publishIdle() {
        val route = active.value
        val phase = when {
            route == null -> RoutePhase.NONE
            route.done -> RoutePhase.FINISHED
            else -> RoutePhase.WAITING_FOR_BIKE
        }
        publish(route, phase)
    }

    companion object {
        val REQUEST = GnssRequest(intervalMillis = 1_000L, minDistanceMeters = 0.0, maxUpdateDelayMillis = 0L)

        /** More than a recorded ride allows: a bearing stands a poor position, and the end asks for its own. */
        const val MAX_ACCURACY_METERS = 50.0
        const val SIGNAL_LOST_MILLIS = 15_000L
        const val FINISHED_MILLIS = 30_000L
    }
}
