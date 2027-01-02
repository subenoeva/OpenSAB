package com.opensab.cluster.ride

import com.opensab.cluster.DefaultPopUpBand
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpHost
import com.opensab.cluster.ShownPopUp
import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.RecordingStripBand
import com.opensab.cluster.strip.StripChoice
import com.opensab.cluster.strip.StripStage
import com.opensab.cluster.text.RideFigures
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpFunction.Companion.IDLE_STRIPS
import com.opensab.sab.session.projection.PopUpFunction.MESSAGE_PREVIEW
import com.opensab.sab.session.projection.PopUpFunction.NOW_PLAYING
import com.opensab.sab.session.projection.PopUpFunction.RIDE_SUMMARY
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RideSummaryStripTest {

    private val band = RecordingStripBand(RIDE_SUMMARY)
    private val choices = MutableStateFlow(IdleStripChoices(rideSummary = StripChoice(true)))
    private val controller = RecordingRideController(ride())
    private val settings = MutableStateFlow(RideSettings())
    private val stage = MutableStateFlow(StripStage(IDLE_STRIPS, turn = 1))
    private val capabilities = MutableStateFlow(VehicleCapabilitiesHolder().state.value)
    private val language = MutableStateFlow<String?>("en")

    private var figuresAsked = 0
    private val speeds = mutableListOf<Double>()
    private val figures = object : RideFigures {
        override fun distance(meters: Double, unit: RideDistanceUnit): String {
            figuresAsked++
            return englishRideFigures.distance(meters, unit)
        }

        override fun clock(millis: Long): String {
            figuresAsked++
            return englishRideFigures.clock(millis)
        }

        override fun speed(metersPerSecond: Double, unit: RideDistanceUnit): String {
            figuresAsked++
            speeds += metersPerSecond
            return englishRideFigures.speed(metersPerSecond, unit)
        }
    }

    /** At the start of each test, [elapsed] milliseconds into the ride. */
    private fun ride(
        meters: Double = 42_300.0,
        elapsed: Long = 2_280_000,
        status: LiveRideStatus = LiveRideStatus.RECORDING
    ) = LiveRide(
        segmentId = "a",
        startMillis = -elapsed,
        distanceMeters = meters,
        status = status,
        pausedSinceMillis = if (status == LiveRideStatus.PAUSED) 0L else null
    )

    private fun TestScope.strip(on: PopUpBand = band) = RideSummaryStrip(
        choices, controller, settings, stage, capabilities, on, englishClusterText, figures, language
    ) { testScheduler.currentTime }

    private fun TestScope.start(on: PopUpBand = band): RideSummaryStrip =
        strip(on).also {
            it.start(backgroundScope)
            runCurrent()
        }

    private fun TestScope.pass(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    /** What is up with [live], on its own. */
    private fun TestScope.textOf(live: LiveRide?): String? {
        controller.live.value = live
        val strip = start()
        val text = band.asked.lastOrNull()
        strip.stop()
        band.asked.clear()
        return text
    }

    @Test
    fun itSaysWhatTheRideIsDoing() = runTest {
        assertEquals("42.3 km · 0:38 · 67 km/h", textOf(ride()))
        assertEquals("0.4 km · 0:00", textOf(ride(meters = 400.0, elapsed = 30_000)))
        assertEquals("Paused · 42.3 km · 0:38", textOf(ride(status = LiveRideStatus.PAUSED)))
        settings.value = RideSettings(distanceUnit = RideDistanceUnit.MILES)
        assertEquals("26.3 mi · 0:38 · 42 mph", textOf(ride()))

        for (status in LiveRideStatus.entries - LiveRideStatus.RECORDING - LiveRideStatus.PAUSED) {
            assertEquals("$status", null, textOf(ride(status = status)))
        }
        assertEquals(null, textOf(null))
    }

    @Test
    fun theAverageIsInMetersPerSecond() = runTest {
        start()
        assertEquals(18.55, speeds.single(), 0.01)
    }

    @Test
    fun positionsDoNotWrite() = runTest {
        start()
        repeat(60) {
            controller.live.update { it?.copy(distanceMeters = it.distanceMeters + 10) }
            pass(250.milliseconds)
            if (it < 59) assertEquals(1, band.asked.size)
        }
        assertEquals(listOf("42.3 km · 0:38 · 67 km/h", "42.9 km · 0:38 · 67 km/h"), band.asked)
    }

    @Test
    fun aPauseIsToldAtOnceAndThenItIsQuiet() = runTest {
        start()
        pass(1.seconds)
        controller.live.update { it?.copy(status = LiveRideStatus.PAUSED, pausedSinceMillis = 1_000) }
        runCurrent()
        assertEquals("Paused · 42.3 km · 0:38", band.asked.last())
        val asked = band.asked.size
        val drawn = figuresAsked

        pass(5.minutes)
        assertEquals(asked, band.asked.size)
        assertEquals(drawn, figuresAsked)

        controller.live.update { it?.copy(status = LiveRideStatus.RECORDING, pausedSinceMillis = null, pausedMillis = 300_000) }
        runCurrent()
        assertEquals("42.3 km · 0:38 · 67 km/h", band.asked.last())
        assertEquals(asked + 1, band.asked.size)
    }

    @Test
    fun onlyARecordingInSightIsRefreshed() = runTest {
        val on = choices.value
        val modals = capabilities.value
        val quiet = mapOf<String, () -> Unit>(
            "off" to { choices.value = IdleStripChoices() },
            "no popups" to { capabilities.value = modals.copy(segmentDisplay = true) },
            "no room" to { stage.value = StripStage(IDLE_STRIPS - RIDE_SUMMARY, turn = 1) },
            "waiting" to { controller.live.value = ride(status = LiveRideStatus.WAITING_FOR_FIX) },
            "no receiver" to { controller.live.value = ride(status = LiveRideStatus.GNSS_OFF) },
            "no permission" to { controller.live.value = ride(status = LiveRideStatus.LOCATION_NEEDS_APP) }
        )
        for ((name, set) in quiet) {
            choices.value = on
            capabilities.value = modals
            stage.value = StripStage(IDLE_STRIPS, turn = 1)
            controller.live.value = ride()
            set()
            val strip = start()
            pass(60.seconds)
            strip.stop()
            assertEquals(name, 0, figuresAsked)
            assertEquals(name, emptyList<String?>(), band.asked)
        }
    }

    @Test
    fun otherPagesDoNotHurryTheRide() = runTest {
        start()
        repeat(60) {
            stage.value = StripStage(IDLE_STRIPS - if (it % 2 == 0) NOW_PLAYING else MESSAGE_PREVIEW, turn = 1)
            pass(1.seconds)
        }
        assertEquals(5, band.shown.size)
        assertEquals(0, band.withdrawals)
    }

    @Test
    fun anotherTurnWritesItAgain() = runTest {
        start()
        pass(10.seconds)
        stage.update { it.copy(turn = 3) }
        runCurrent()
        assertEquals(2, band.shown.size)
        pass(14_999.milliseconds)
        assertEquals(2, band.shown.size)
        pass(1.milliseconds)
        assertEquals(3, band.shown.size)
    }

    /** The clock may run before the strip has heard that the screen is gone, or that it was turned off. */
    @Test
    fun aRefreshAsTheScreenIsLostShowsNothing() = runTest {
        for (lose in listOf({ stage.value = StripStage(turn = 2) }, { choices.value = IdleStripChoices() })) {
            stage.value = StripStage(IDLE_STRIPS, turn = 1)
            band.asked.clear()
            // Asked for before the refresh, so it runs first in the same instant.
            backgroundScope.launch {
                delay(15.seconds)
                lose()
            }
            runCurrent()
            val strip = start()
            pass(1.minutes)
            assertEquals(1, band.shown.size)
            assertEquals("and it is not left up", null, band.asked.last())
            strip.stop()
        }
    }

    @Test
    fun comingBackFromTheActionsCountsAfresh() = runTest {
        start()
        stage.value = StripStage(IDLE_STRIPS - RIDE_SUMMARY, turn = 1)
        pass(5.seconds)
        assertEquals(null, band.asked.last())
        controller.live.update { it?.copy(distanceMeters = 43_000.0) }
        pass(1.seconds)
        stage.value = StripStage(IDLE_STRIPS, turn = 1)
        runCurrent()
        assertEquals("43.0 km · 0:38 · 68 km/h", band.asked.last())
    }

    @Test
    fun aNewUnitOrLanguageIsToldAtOnce() = runTest {
        start()
        settings.value = RideSettings(distanceUnit = RideDistanceUnit.MILES)
        runCurrent()
        assertEquals(listOf("42.3 km · 0:38 · 67 km/h", "26.3 mi · 0:38 · 42 mph"), band.asked)
        language.value = "es"
        runCurrent()
        assertEquals(3, band.shown.size)
    }

    /** A write that failed is the business of the band, which sends what it had. */
    @Test
    fun aRetryIsNotARefresh() = runTest {
        val projector = RecordingScreenProjector().apply { failPopUpWith = IOException() }
        val holder = VehicleCapabilitiesHolder()
        val host = object : PopUpHost {
            override suspend fun pageWritten() = Unit
            override fun onCovered(popUp: ShownPopUp) = Unit
            override fun onUncovered() = Unit
            override fun idleHold() = ScreenHold(ScreenGrant.CONFIRMED)
        }
        val real = DefaultPopUpBand(projector, holder, ActiveIndicatorsPublisher(projector), host)
        real.start(backgroundScope)
        start(real)
        assertEquals(1, projector.shownPopUps.size)
        projector.failPopUpWith = null
        controller.live.update { it?.copy(distanceMeters = 43_000.0) }
        val drawn = figuresAsked

        pass(1.seconds)
        assertEquals(2, projector.shownPopUps.size)
        assertEquals(projector.shownPopUps[0], projector.shownPopUps[1])
        pass(13_999.milliseconds)
        assertEquals(drawn, figuresAsked)
        assertEquals(2, projector.shownPopUps.size)
        pass(1.milliseconds)
        assertEquals(3, projector.shownPopUps.size)
        assertNotEquals(projector.shownPopUps[1], projector.shownPopUps[2])
    }

    @Test
    fun stoppingTakesDownOnlyWhatItPutUp() = runTest {
        controller.live.value = null
        start().stop()
        assertEquals(emptyList<String?>(), band.asked)

        controller.live.value = ride()
        val strip = start()
        strip.stop()
        strip.stop()
        assertEquals(1, band.withdrawals)
        pass(1.minutes)
        assertEquals(1, band.shown.size)
    }
}
