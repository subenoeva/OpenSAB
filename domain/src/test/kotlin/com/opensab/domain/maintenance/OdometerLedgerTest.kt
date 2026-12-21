package com.opensab.domain.maintenance

import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.store.RideDocument
import org.junit.Assert.assertEquals
import org.junit.Test

class OdometerLedgerTest {

    private val bike = "02:00:00:00:00:0A"
    private val other = "02:00:00:00:00:0B"

    private fun ride(id: String, km: Double?, vararg segments: String, address: String? = bike, unsupported: Boolean = false) = RideDocument(
        id = id,
        vehicleAddress = address,
        segmentIds = segments.toList(),
        summary = km?.let { RideSummary(1, 0, 1, it * 1_000, 1, 1) },
        unsupported = unsupported,
    )

    private fun OdometerLedger.then(vararg rides: RideDocument) = reconcile(bike, rides.toList())
    private fun assertKm(km: Double, ledger: OdometerLedger) = assertEquals(km, ledger.totalMeters / 1_000, 0.001)

    @Test
    fun onlyTheRidesOfTheBikeCount() {
        assertKm(30.0, OdometerLedger().then(ride("a", 10.0, "1"), ride("b", 20.0, "2"), ride("c", 99.0, "3", address = other), ride("d", 7.0, "4", address = null)))
    }

    @Test
    fun theAddressIsComparedIgnoringCase() {
        assertKm(10.0, OdometerLedger().then(ride("a", 10.0, "1", address = bike.lowercase())))
    }

    @Test
    fun aRideThatGrowsCountsItsNewLengthOnce() {
        assertKm(25.0, OdometerLedger().then(ride("a", 10.0, "1")).then(ride("a", 25.0, "1", "2")))
    }

    @Test
    fun aDeletedRideKeepsItsDistance() {
        val ledger = OdometerLedger().then(ride("a", 10.0, "1"), ride("b", 20.0, "2")).then(ride("b", 20.0, "2"))
        assertKm(30.0, ledger)
        assertKm(30.0, ledger.then())
        assertKm(35.0, ledger.then().then(ride("c", 5.0, "3")))
    }

    @Test
    fun reconcilingTwiceChangesNothing() {
        val once = OdometerLedger().then(ride("a", 10.0, "1")).then()
        assertEquals(once, once.then())
    }

    @Test
    fun joiningTwoRidesNeitherLosesNorRepeatsDistance() {
        assertKm(31.0, OdometerLedger().then(ride("a", 10.0, "1"), ride("b", 20.0, "2")).then(ride("a", 31.0, "1", "2")))
    }

    @Test
    fun splittingARideKeepsTheTotal() {
        assertKm(30.0, OdometerLedger().then(ride("a", 30.0, "1", "2")).then(ride("a", 10.0, "1"), ride("c", 20.0, "2")))
    }

    @Test
    fun splittingAndDeletingBetweenTwoLooksCountsTheRestOnce() {
        assertKm(30.0, OdometerLedger().then(ride("a", 30.0, "1", "2")).then(ride("c", 20.0, "2")))
    }

    @Test
    fun deletingARideStillRecordingKeepsWhatWasRidden() {
        val deleted = OdometerLedger().then(ride("a", 10.0, "1", "2")).then(ride("n", null, "2"))
        assertKm(10.0, deleted)
        assertKm(14.0, deleted.then(ride("n", 4.0, "2")))
    }

    @Test
    fun aRideThatComesBackIsNotCountedTwice() {
        assertKm(10.0, OdometerLedger().then(ride("a", 10.0, "1")).then().then(ride("a", 10.0, "1")))
    }

    @Test
    fun aRideThatBecomesUnreadableKeepsItsLastDistance() {
        assertKm(10.0, OdometerLedger().then(ride("a", 10.0, "1")).then(ride("a", null, "1", unsupported = true)))
    }

    @Test
    fun aRideWithNoSegmentsListedIsStillFollowed() {
        assertKm(10.0, OdometerLedger().then(ride("a", 10.0)).then())
    }

    @Test
    fun aRideJoinedIntoAnotherBikesRideFollowsThatRide() {
        val before = arrayOf(ride("a", 10.0, "1"), ride("b", 20.0, "2", address = other))
        val after = arrayOf(ride("b", 30.0, "2", "1", address = other))
        assertKm(0.0, OdometerLedger().then(*before).then(*after))
        assertKm(30.0, OdometerLedger().reconcile(other, before.toList()).reconcile(other, after.toList()))
    }
}
