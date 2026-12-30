package com.opensab.sab.protocol.assignment

import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.protocol.vehicle.VehicleType
import kotlin.test.Test
import kotlin.test.assertEquals

class ColorRegistrationPolicyTest {

    private fun recordsFor(seriesCode: String, vehicleType: Int = VehicleType.MOTORCYCLE): Int {
        val info = VehicleInformation(vehicleType, byteArrayOf(7), SwitchType.TYPE_B, 1, seriesCode, DestinationId.EU)
        return AssignmentBuilder.buildStandardAssignmentSequence(ColorRegistrationPolicy.isNeeded(info)).size
    }

    @Test
    fun theTenSeriesWithoutAPaletteRegisterNoColors() {
        val without = listOf("03F5", "0365", "03BC", "0401", "0434", "0448", "04B6", "03B5", "04B5", "052B")
        for (series in without) assertEquals(10, recordsFor(series), series)
    }

    @Test
    fun theOthersRegisterThem() {
        for (series in listOf("0536", "044F")) assertEquals(27, recordsFor(series), series)
    }

    @Test
    fun whatIsUnknownRegistersThem() {
        assertEquals(27, recordsFor(""))
        assertEquals(27, recordsFor("0536", VehicleType.UNKNOWN))
    }

    @Test
    fun aCarHasNoPalette() = assertEquals(10, recordsFor("0536", VehicleType.AUTOMOTIVE))

    @Test
    fun theCaseOfTheSeriesDoesNotMatter() = assertEquals(10, recordsFor("052b"))

    /** A whole code, not the end of a longer one. */
    @Test
    fun onlyTheExactSeriesCounts() = assertEquals(27, recordsFor("000003F5"))
}
