package com.opensab.app.ui.rides

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.RideDistanceUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LiveChipTextTest {

    private val live = LiveRide("s", startMillis = 1_000_000, distanceMeters = 42_300.0, status = LiveRideStatus.RECORDING)

    @Test
    fun recordingShowsDistanceAndElapsedTime() {
        assertEquals(
            LiveChipText.Recording("42,3 km", "1:12"),
            LiveChipText.of(live, RideDistanceUnit.KILOMETERS, nowMillis = 1_000_000 + 4_320_000, Locale.forLanguageTag("es-ES"))
        )
    }

    @Test
    fun aPausedRideShowsItsClockStandingStill() {
        val paused = live.copy(status = LiveRideStatus.PAUSED, pausedMillis = 60_000, pausedSinceMillis = 1_000_000 + 4_380_000)

        for (later in listOf(0L, 3_600_000L)) {
            assertEquals(
                LiveChipText.Paused("42.3 km", "1:12"),
                LiveChipText.of(paused, RideDistanceUnit.KILOMETERS, nowMillis = 1_000_000 + 4_380_000 + later, Locale.US)
            )
        }
    }

    @Test
    fun theClockOfAResumedRideLeavesThePauseOut() {
        val resumed = live.copy(pausedMillis = 600_000)

        assertEquals(LiveChipText.Recording("42.3 km", "1:12"), LiveChipText.of(resumed, RideDistanceUnit.KILOMETERS, 1_000_000 + 4_920_000, Locale.US))
    }

    @Test
    fun withoutAFixYetItSaysSo() {
        assertEquals(LiveChipText.WaitingForFix, LiveChipText.of(live.copy(status = LiveRideStatus.WAITING_FOR_FIX), RideDistanceUnit.KILOMETERS, 0, Locale.US))
    }

    @Test
    fun withoutTheLocationTypeItAsksForTheApp() {
        assertEquals(LiveChipText.NeedsApp, LiveChipText.of(live.copy(status = LiveRideStatus.LOCATION_NEEDS_APP), RideDistanceUnit.KILOMETERS, 0, Locale.US))
    }

    @Test
    fun withTheGpsOffTheChipSaysSo() {
        assertEquals(LiveChipText.GnssOff, LiveChipText.of(live.copy(status = LiveRideStatus.GNSS_OFF), RideDistanceUnit.KILOMETERS, 0, Locale.US))
    }
}
