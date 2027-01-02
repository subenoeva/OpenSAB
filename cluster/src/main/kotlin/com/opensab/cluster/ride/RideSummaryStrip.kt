package com.opensab.cluster.ride

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.StripStage
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * The ride being recorded, in sight under the other pages: how far, for how long and how fast on average.
 *
 * The figures are refreshed every [REFRESH_EVERY] and not with each position, which would write to the
 * cluster all the time. What changes the ride itself, or how it is written, is told at once.
 */
class RideSummaryStrip(
    private val choices: StateFlow<IdleStripChoices>,
    private val controller: RideController,
    private val settings: StateFlow<RideSettings>,
    private val stage: StateFlow<StripStage>,
    private val capabilities: StateFlow<VehicleCapabilities>,
    private val band: PopUpBand,
    private val copy: ClusterTextResolver,
    private val figures: RideFigures,
    private val language: StateFlow<*>,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private var job: Job? = null
    private var isUp = false

    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch { reasonsToWrite().collectLatest { keepInSight() } }
    }

    fun stop() {
        job?.cancel()
        job = null
        drop()
    }

    /**
     * Each one cut down to what concerns the ride. The whole [stage] changes with pages that leave the ride
     * its place, and the whole ride with every position: either would start the count again.
     */
    private fun reasonsToWrite(): Flow<Unit> = combine(
        listOf(
            choices.map { it.rideSummary.value },
            capabilities.map { it.supportsModals },
            stage.map { (PopUpFunction.RIDE_SUMMARY in it.room) to it.turn },
            settings.map { it.distanceUnit },
            language,
            controller.live.map { ride -> ride?.let { Triple(it.segmentId, it.status, it.pausedMillis) } }
        ).map { it.distinctUntilChanged() }
    ) { }

    private suspend fun keepInSight() {
        while (true) {
            // Nothing may suspend between this line and the band: the engine could shut the room in there.
            val ride = controller.live.value.takeIf { hasRoom() }
            val text = ride?.let(::textOf) ?: return drop()
            isUp = true
            band.show(PopUpFunction.RIDE_SUMMARY, LiveScreenPresets.rideSummaryStrip(text))
            // Neither the distance nor the time of a paused ride goes on.
            if (ride.status != LiveRideStatus.RECORDING) return
            delay(REFRESH_EVERY)
        }
    }

    private fun hasRoom(): Boolean = choices.value.rideSummary.value &&
        capabilities.value.supportsModals &&
        PopUpFunction.RIDE_SUMMARY in stage.value.room

    /** Null while nothing is being recorded. */
    private fun textOf(ride: LiveRide): String? {
        val isPaused = ride.status == LiveRideStatus.PAUSED
        if (!isPaused && ride.status != LiveRideStatus.RECORDING) return null
        val unit = settings.value.distanceUnit
        val elapsed = ride.elapsedActiveMillis(nowMillis())
        return listOfNotNull(
            if (isPaused) copy.resolve(ClusterToken.RIDE_PAUSED) else null,
            figures.distance(ride.distanceMeters, unit),
            figures.clock(elapsed),
            // An average of a few seconds says nothing.
            if (isPaused || elapsed < AVERAGE_FROM_MILLIS) null
            else figures.speed(ride.distanceMeters * MILLIS_PER_SECOND / elapsed, unit)
        ).joinToString(" · ")
    }

    private fun drop() {
        if (!isUp) return
        isUp = false
        band.withdraw(PopUpFunction.RIDE_SUMMARY)
    }

    private companion object {
        val REFRESH_EVERY = 15.seconds
        const val AVERAGE_FROM_MILLIS = 60_000L
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
