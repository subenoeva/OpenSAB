package com.opensab.domain.ride

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveRideTest {

    private val live = LiveRide("s", T0, 1_000.0, LiveRideStatus.RECORDING)

    private fun minutes(count: Long) = T0 + count * 60_000

    @Test
    fun recordingTheTimeGoesOn() {
        assertEquals(600_000L, live.elapsedActiveMillis(minutes(10)))
    }

    @Test
    fun pausedItStandsStill() {
        val paused = live.copy(status = LiveRideStatus.PAUSED, pausedSinceMillis = minutes(10))

        assertEquals(600_000L, paused.elapsedActiveMillis(minutes(10)))
        assertEquals(600_000L, paused.elapsedActiveMillis(minutes(45)))
    }

    @Test
    fun pausesThatAreOverAreTakenOff() {
        assertEquals(480_000L, live.copy(pausedMillis = 2 * 60_000).elapsedActiveMillis(minutes(10)))
        assertEquals(480_000L, live.copy(pausedMillis = 2 * 60_000, pausedSinceMillis = minutes(10)).elapsedActiveMillis(minutes(20)))
    }

    @Test
    fun aClockSetBackNeverGoesUnderZero() {
        assertEquals(0L, live.elapsedActiveMillis(T0 - 5_000))
    }

    @Test
    fun withoutPausesTheOdometerIsTheDistance() {
        assertEquals(1_000.0, live.odometerMeters, 0.0)
    }
}
