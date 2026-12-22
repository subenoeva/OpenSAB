package com.opensab.app.ui.rides

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.SegmentDocument
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** The ride store for screen tests: rides set by the test, commands recorded and not applied. */
class FakeRideLibrary(rides: List<LoadedRide> = emptyList()) : RideLibrary {
    private val loaded = rides.associateBy { it.document.id }.toMutableMap()
    private val _rides = MutableStateFlow(rides.map { it.document })
    val commands = mutableListOf<RideCommand>()

    override val rides: StateFlow<List<RideDocument>> = _rides

    override val waiting = MutableStateFlow(0)

    override val saved: SharedFlow<RideDocument> = MutableSharedFlow()

    override suspend fun load(rideId: String): LoadedRide? = loaded[rideId]

    override suspend fun flush() = Unit

    override fun submit(command: RideCommand) {
        commands += command
    }

    companion object {
        const val START = 1_781_429_400_000L

        fun ride(id: String, hoursLater: Long = 0, title: String? = null, vehicle: String = "CB650R", km: Double = 1.23): LoadedRide {
            val t = START + hoursLater * 3_600_000
            val fixes = (0..20).map {
                Fix(timeMillis = t + it * 5_000L, latitude = 42.5 + it * 0.0004, longitude = -8.8 + it * 0.0003, altitudeMeters = 10.0 + it, speedMps = 10.0 + it % 5)
            }
            val segment = SegmentDocument("s-$id", startMillis = t, endMillis = t + 100_000, closeKind = CloseKind.SESSION_CLOSED, fixCount = fixes.size)
            val summary = RideSummary(1, t, t + 100_000, km * 1_000, 100_000, 90_000, averageMovingSpeedMps = 12.0, maxSpeedMps = 14.0)
            return LoadedRide(
                RideDocument(id = id, title = title, vehicleName = vehicle, segmentIds = listOf(segment.id), summary = summary),
                listOf(LoadedSegment(segment, fixes, emptyList())),
            )
        }
    }
}

/** Export files under a temporary directory. */
class TempRideExportFiles : com.opensab.app.ui.rides.RideExportFiles {
    val dir: File = kotlin.io.path.createTempDirectory("ride-exports").toFile().apply { deleteOnExit() }
    var cleared = 0

    override fun file(name: String): File = File(dir, name)

    override fun clear() {
        cleared++
    }
}
