package com.opensab.app.ui.rides

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideHalt
import com.opensab.domain.ride.RideHaltCause
import org.junit.Assert.assertEquals
import org.junit.Test

class RideChipStateTest {

    private val recording = LiveRide("s", 0L, 1_000.0, LiveRideStatus.RECORDING)

    @Test
    fun aRideBeingRecordedShowsItself() {
        assertEquals(RideChipState.Live(recording), RideChipState.of(recording, halted = null, enabled = true, preciseGranted = true))
    }

    @Test
    fun withoutTheLocationTypeTheLiveRideSaysSo() {
        val waiting = recording.copy(status = LiveRideStatus.LOCATION_NEEDS_APP)

        assertEquals(RideChipState.Live(waiting), RideChipState.of(waiting, halted = null, enabled = true, preciseGranted = true))
    }

    @Test
    fun withoutPreciseLocationItAsksForIt() {
        assertEquals(RideChipState.NeedsPrecise, RideChipState.of(recording, halted = null, enabled = true, preciseGranted = false))
    }

    @Test
    fun aLogTurnedOffSaysItIsOff() {
        assertEquals(RideChipState.Off, RideChipState.of(null, halted = null, enabled = false, preciseGranted = true))
    }

    @Test
    fun aSessionWhoseRecorderHasNotStartedIsWaiting() {
        assertEquals(RideChipState.Starting, RideChipState.of(null, halted = null, enabled = true, preciseGranted = true))
    }

    @Test
    fun aRideTheBatteryStoppedIsNotAboutToStart() {
        assertEquals(RideChipState.Stopped, RideChipState.of(null, stopped, enabled = true, preciseGranted = true))
    }

    @Test
    fun eachReasonGivesWayToTheOneBefore() {
        assertEquals(RideChipState.Live(recording), RideChipState.of(recording, stopped, enabled = true, preciseGranted = true))
        assertEquals(RideChipState.NeedsPrecise, RideChipState.of(null, stopped, enabled = true, preciseGranted = false))
        assertEquals(RideChipState.Off, RideChipState.of(recording, stopped, enabled = false, preciseGranted = false))
    }

    private val stopped = RideHalt(RideHaltCause.LOW_BATTERY, last = recording)
}
