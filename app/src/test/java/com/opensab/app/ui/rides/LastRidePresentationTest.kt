package com.opensab.app.ui.rides

import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit.KILOMETERS
import com.opensab.domain.settings.RideDistanceUnit.MILES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class LastRidePresentationTest {

    private fun ride(id: String, hoursLater: Long = 0, vehicle: String = "CB650R") =
        FakeRideLibrary.ride(id, hoursLater, vehicle = vehicle).document

    private fun lastOf(vararg rides: RideDocument) = LastRidePresentation.of(rides.toList(), KILOMETERS)

    private fun topOfTheLog(vararg rides: RideDocument) =
        RidesPresentation.months(rides.toList(), ZoneOffset.UTC, RideFilter(), "").first().rides.first()

    @Test
    fun `without rides there is nothing to show`() {
        assertNull(lastOf())
        assertNull("nothing is known of it yet", lastOf(ride("a").copy(summary = null)))
    }

    @Test
    fun `it is the ride at the top of the log, also when two start together`() {
        val rides = arrayOf(ride("b", 5), ride("c", 5), ride("a", 1))

        assertEquals("b", lastOf(*rides)?.ride?.id)
        assertEquals(topOfTheLog(*rides), lastOf(*rides)?.ride)
    }

    @Test
    fun `an old ride imported today does not pass for the last one`() {
        val old = ride("imported", hoursLater = -24 * 400)

        assertEquals("a", lastOf(old, ride("a"))?.ride?.id)
        assertEquals("a", lastOf(ride("a"), old)?.ride?.id)
    }

    @Test
    fun `a deleted ride gives way to the one before it`() {
        val before = ride("a")
        assertEquals("b", lastOf(ride("b", 1), before)?.ride?.id)
        assertEquals("a", lastOf(before)?.ride?.id)
    }

    @Test
    fun `the unit and the motorcycle are told as in the log`() {
        assertEquals(MILES, LastRidePresentation.of(listOf(ride("a")), MILES)?.unit)
        assertFalse(lastOf(ride("a"), ride("b", 1))!!.showVehicle)
        assertTrue(lastOf(ride("a"), ride("b", 1, vehicle = "Forza 750"))!!.showVehicle)
    }
}
