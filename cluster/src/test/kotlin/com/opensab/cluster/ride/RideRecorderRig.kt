package com.opensab.cluster.ride

import com.opensab.domain.ride.BatteryState
import com.opensab.domain.ride.DeviceConditions
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RideController
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.RideSessionInfo
import com.opensab.domain.ride.RideSignals
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.RideSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlin.math.cos

/** A real [RideRecorder] over sources that count who is listening. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RideRecorderRig(private val scope: TestScope, settings: Flow<RideSettings> = MutableStateFlow(RideSettings())) {

    val battery = MutableStateFlow(BatteryState(percent = 80, charging = false))
    val commands = mutableListOf<RideCommand>()

    var positionsActive = 0
        private set
    var pressureActive = 0
        private set

    private val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 64)
    private var ids = 0

    private val recorder = RideRecorder(
        sink = { commands += it },
        positions = {
            flow {
                positionsActive++
                try {
                    emitAll(fixes)
                } finally {
                    positionsActive--
                }
            }
        },
        pressure = {
            flow {
                pressureActive++
                try {
                    awaitCancellation()
                } finally {
                    pressureActive--
                }
            }
        },
        conditions = DeviceConditions(battery, MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(true)),
        signals = RideSignals(emptyFlow(), emptyFlow()),
        settings = settings,
        clock = ::nowMillis,
        newId = { "seg${ids++}" }
    )

    /** What the page asked for and was not refused, in order. */
    val calls = mutableListOf<String>()

    val controller: RideController = object : RideController by recorder {
        override fun pause() = recorder.pause().also { if (it) calls += "pause" }
        override fun resume() = recorder.resume().also { if (it) calls += "resume" }
        override fun markSpot() = recorder.markSpot().also { if (it) calls += "markSpot" }
        override fun endAndSave() = recorder.endAndSave().also { calls += "endAndSave" }
        override fun startNew() = recorder.startNew().also { if (it != null) calls += "startNew" }
    }

    fun nowMillis(): Long = scope.testScheduler.currentTime

    fun connect(session: CoroutineScope = scope.backgroundScope) =
        recorder.start(session, RideSessionInfo(sessionId = 1, vehicleAddress = null, vehicleName = null))

    /** Ten metres east per second. */
    suspend fun fix(second: Long) = fixes.emit(
        Fix(
            timeMillis = second * 1_000,
            latitude = LATITUDE,
            longitude = second * 10 / (METERS_PER_DEGREE * cos(Math.toRadians(LATITUDE))),
            speedMps = 10.0,
            horizontalAccuracyMeters = 5.0
        )
    )

    private companion object {
        const val LATITUDE = 42.5
        const val METERS_PER_DEGREE = 111_320.0
    }
}
