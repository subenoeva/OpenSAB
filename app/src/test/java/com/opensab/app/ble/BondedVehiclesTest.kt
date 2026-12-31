package com.opensab.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BondedVehiclesTest {

    private val known = "02:00:00:AB:CD:01"
    private val stranger = "02:00:00:AB:CD:02"

    private fun motorcycles(vararg bonded: BondedDevice, knownMacs: Set<String> = setOf(known)) =
        BondedVehicles.motorcyclesIn(bonded.toList(), knownMacs)

    @Test
    fun oneOnFileCountsWithoutAName() {
        val device = BondedDevice(null, known)

        assertEquals(listOf(device), motorcycles(device))
    }

    @Test
    fun theNameOfTheClusterIsEnoughForOneNeverSeen() {
        val device = BondedDevice("HONDA BTU 1234", stranger)

        assertEquals(listOf(device), motorcycles(device))
    }

    @Test
    fun everythingElseThePhoneIsPairedWithStaysOut() {
        val others = arrayOf(BondedDevice("Helmet headset", stranger), BondedDevice(null, stranger))

        assertTrue(motorcycles(*others).isEmpty())
    }

    @Test
    fun theCaseOfTheAddressDoesNotMatter() {
        val device = BondedDevice(null, known.lowercase())

        assertEquals(listOf(device), motorcycles(device))
        assertEquals(1, motorcycles(BondedDevice(null, known), knownMacs = setOf(known.lowercase())).size)
    }
}
