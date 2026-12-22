package com.opensab.app.e2e

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.route.GpxReadResult
import com.opensab.domain.ride.Fix
import com.opensab.sab.protocol.assignment.FunctionId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GPX follower through the real graph, read off the bytes that reach the cluster. */
@OptIn(ExperimentalCoroutinesApi::class)
class GpxRouteE2eTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val gpx = "<gpx><trk><trkseg>" +
        (0..40).joinToString("") { "<trkpt lat=\"${42.5 + it * 0.001}\" lon=\"-8.8\"/>" } + "</trkseg></trk></gpx>"

    private suspend fun TestScope.fix(harness: SessionHarness, second: Int, latitude: Double) {
        harness.ridePositions.emit(Fix(second * 1_000L, latitude, -8.8, horizontalAccuracyMeters = 4.0))
        advanceTimeBy(1_000)
        runCurrent()
    }

    @Test
    fun `the navigation page shows distance and bearing, and gives way to a navigation app`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        assertTrue(harness.routeNavigator.load(gpx.byteInputStream()) is GpxReadResult.Success)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        fix(harness, 0, 42.5)

        // Weather comes first in the carousel.
        harness.btu.press(FunctionId.NEXT)
        runCurrent()
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        fix(harness, 10, 42.501)
        val own = harness.btu.baseFrames().last().payload
        assertTrue(own.containsAscii("4.3 km"))
        assertTrue(own.containsAscii("NORTH - ROUTE_END"))

        harness.navigationBus.post(NavInstruction("Turn", "Main Street", "90 m", ManeuverType.TURN_LEFT))
        runCurrent()
        fix(harness, 20, 42.503)
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Main Street"))

        harness.navigationBus.post(null)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("4.1 km"))
    }

    @Test
    fun `an app that was guiding before connecting is what the cluster shows`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        harness.routeNavigator.load(gpx.byteInputStream())
        harness.navigationBus.post(NavInstruction("Turn", "Main Street", "90 m", ManeuverType.TURN_LEFT))
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        fix(harness, 0, 42.5)
        harness.btu.press(FunctionId.NEXT)
        runCurrent()
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertTrue(harness.btu.baseFrames().last().payload.containsAscii("Main Street"))
    }

    @Test
    fun `with no route loaded the only fixes asked for are the ride log's`() = testScope.runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        runCurrent()
        assertEquals(1, harness.ridePositions.requests.size)
    }
}
