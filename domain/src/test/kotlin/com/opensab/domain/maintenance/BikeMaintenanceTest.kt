package com.opensab.domain.maintenance

import com.opensab.domain.maintenance.MaintenanceKind.CHAIN
import com.opensab.domain.maintenance.MaintenanceKind.INSPECTION
import com.opensab.domain.maintenance.MaintenanceKind.OIL
import com.opensab.domain.maintenance.MaintenanceKind.TIRES
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentMileage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BikeMaintenanceTest {

    private val bike = "02:00:00:00:00:0A"
    private val today = LocalDate.of(2026, 3, 1)
    private val now = 1_000_000L

    private fun ride(id: String, km: Double) =
        RideDocument(id, vehicleAddress = bike, segmentIds = listOf("s$id"), mileage = listOf(SegmentMileage("s$id", bike, km * 1_000, now + 1)))

    private fun started() = BikeMaintenance.start(today, now)
    private fun BikeMaintenance.rode(vararg rides: RideDocument) = reconcile(bike, rides.toList())
    private fun BikeMaintenance.level(kind: MaintenanceKind, day: LocalDate = today) = status(kind, day).level
    private fun BikeMaintenance.kmLeft(kind: MaintenanceKind) = status(kind, today).metersLeft!! / 1_000

    @Test
    fun aBikeWithNoRecordIsOff() = assertFalse(BikeMaintenance().enabled)

    @Test
    fun startingCountsFromNowAndNotFromTheRidesAlreadyInTheLog() {
        val old = SegmentMileage("old", bike, 5_000_000.0, now - 1)
        val bike = started().rode(RideDocument("old", vehicleAddress = bike, segmentIds = listOf("old"), mileage = listOf(old)))
        assertTrue(bike.enabled)
        assertEquals(800.0, bike.kmLeft(CHAIN), 0.001)
        assertEquals(MaintenanceLevel.OK, bike.level(CHAIN))
    }

    @Test
    fun distanceFallsDueWithAWarningBefore() {
        val bike = started()
        assertEquals(MaintenanceLevel.OK, bike.rode(ride("a", 700.0)).level(CHAIN))
        assertEquals(MaintenanceLevel.SOON, bike.rode(ride("a", 721.0)).level(CHAIN))
        assertEquals(MaintenanceLevel.DUE, bike.rode(ride("a", 800.0)).level(CHAIN))
        assertEquals(-50.0, bike.rode(ride("a", 850.0)).kmLeft(CHAIN), 0.001)
    }

    @Test
    fun aLongIntervalWarnsAtMostFiveHundredKilometresBefore() {
        val bike = started()
        assertEquals(MaintenanceLevel.OK, bike.rode(ride("a", 11_400.0)).level(TIRES))
        assertEquals(MaintenanceLevel.SOON, bike.rode(ride("a", 11_500.0)).level(TIRES))
    }

    @Test
    fun aDateFallsDueOnTheDayWithNoDistanceRidden() {
        val bike = started().edit(INSPECTION) { it.copy(dueEpochDay = today.plusDays(40).toEpochDay()) }
        assertEquals(MaintenanceLevel.OK, bike.level(INSPECTION))
        assertEquals(MaintenanceLevel.SOON, bike.level(INSPECTION, today.plusDays(10)))
        assertEquals(MaintenanceLevel.SOON, bike.level(INSPECTION, today.plusDays(39)))
        assertEquals(MaintenanceLevel.DUE, bike.level(INSPECTION, today.plusDays(40)))
    }

    @Test
    fun whicheverComesFirstDecides() {
        assertEquals(MaintenanceLevel.DUE, started().level(OIL, today.plusMonths(12)))
        assertEquals(MaintenanceLevel.DUE, started().rode(ride("a", 10_000.0)).level(OIL))
    }

    @Test
    fun theInspectionHasNoDateUntilTheRiderGivesOne() {
        val status = started().status(INSPECTION, today.plusYears(10))
        assertEquals(TaskStatus(MaintenanceLevel.OK, null, null), status)
        assertNull(started().edit(INSPECTION) { it.copy(everyMonths = 12) }.task(INSPECTION).dueEpochDay)
    }

    @Test
    fun aTaskSwitchedOffNeverFallsDue() {
        val bike = started().edit(CHAIN) { it.copy(enabled = false) }.rode(ride("a", 5_000.0))
        assertEquals(MaintenanceLevel.OK, bike.level(CHAIN))
    }

    @Test
    fun markingAsDoneRestartsDistanceAndDate() {
        val later = today.plusMonths(13)
        val done = started().rode(ride("a", 10_500.0)).markDone(OIL, later)
        assertEquals(10_000.0, done.kmLeft(OIL), 0.001)
        assertEquals(later.plusMonths(12).toEpochDay(), done.task(OIL).dueEpochDay)
        assertEquals("the other tasks are untouched", MaintenanceLevel.DUE, done.level(CHAIN))
    }

    @Test
    fun aOneOffDateGoesAwayWhenDone() {
        val bike = started().edit(TIRES) { it.copy(dueEpochDay = today.toEpochDay()) }
        assertNull(bike.markDone(TIRES, today).task(TIRES).dueEpochDay)
    }

    @Test
    fun deletingRidesChangesNothingDue() {
        val bike = started().rode(ride("a", 790.0))
        assertEquals(bike.kmLeft(CHAIN), bike.rode().kmLeft(CHAIN), 0.001)
    }

    @Test
    fun theFirstReadingSetsTheOdometerWithoutCountingAsRidden() {
        val bike = started().rode(ride("a", 100.0)).withReading(24_000_000.0, now + 2)
        assertEquals(24_000_000.0, bike.odometerMeters, 0.001)
        assertEquals(700.0, bike.kmLeft(CHAIN), 0.001)
        assertEquals("the ride before it is in the reading", 24_000_000.0, bike.rode(ride("a", 100.0)).odometerMeters, 0.001)
    }

    @Test
    fun aHigherReadingAddsTheDistanceTheLogMissed() {
        val bike = started().withReading(24_000_000.0, now).rode(ride("a", 100.0)).withReading(24_400_000.0, now + 2)
        assertEquals(400.0, 800.0 - bike.kmLeft(CHAIN), 0.001)
    }

    @Test
    fun aReadingTakenDuringARideCountsOnlyTheRest() {
        val live = LiveRide("sa", 0, 90_000.0, LiveRideStatus.RECORDING)
        val bike = started().withReading(24_000_000.0, now, live).rode(ride("a", 100.0))
        assertEquals(24_010_000.0, bike.odometerMeters, 0.001)
        assertEquals(10_000.0, BikeMaintenance.start(today, now, live).rode(ride("a", 100.0)).odometerMeters, 0.001)
    }

    @Test
    fun aLowerReadingNeverLeavesAServiceInTheFuture() {
        val bike = started().withReading(240_000_000.0, now).markDone(CHAIN, today).withReading(24_000_000.0, now)
        assertEquals(24_000_000.0, bike.odometerMeters, 0.001)
        assertEquals(800.0, bike.kmLeft(CHAIN), 0.001)
    }

    @Test
    fun theLastServiceCanBeMovedBackButNotPastTheOdometer() {
        val bike = started().withReading(24_000_000.0, now)
        assertEquals(300.0, bike.edit(CHAIN) { it.copy(doneAtMeters = 23_500_000.0) }.kmLeft(CHAIN), 0.001)
        assertEquals(800.0, bike.edit(CHAIN) { it.copy(doneAtMeters = 99_000_000.0) }.kmLeft(CHAIN), 0.001)
    }

    @Test
    fun changingTheMonthsMovesTheDateUnlessTheRiderAlsoPickedOne() {
        val picked = today.plusDays(5).toEpochDay()
        assertEquals(today.plusMonths(6).toEpochDay(), started().edit(OIL) { it.copy(everyMonths = 6) }.task(OIL).dueEpochDay)
        assertEquals(picked, started().edit(OIL) { it.copy(everyMonths = 6, dueEpochDay = picked) }.task(OIL).dueEpochDay)
    }

    @Test
    fun eachLevelIsAnnouncedOnce() {
        val soon = started().rode(ride("a", 750.0))
        assertEquals(mapOf(CHAIN to MaintenanceLevel.SOON), soon.unannounced(today))
        val told = soon.announced(soon.outstanding(today), today)
        assertTrue(told.unannounced(today).isEmpty())
        val due = told.rode(ride("a", 801.0))
        assertEquals(mapOf(CHAIN to MaintenanceLevel.DUE), due.unannounced(today))
        assertTrue(due.announced(due.outstanding(today), today).unannounced(today).isEmpty())
    }

    @Test
    fun aRestartedTaskIsAnnouncedAgainNextTime() {
        val due = started().rode(ride("a", 801.0))
        val again = due.announced(due.outstanding(today), today).markDone(CHAIN, today).rode(ride("a", 1_601.0))
        assertEquals(MaintenanceLevel.DUE, again.unannounced(today)[CHAIN])
    }

    @Test
    fun anIntervalMadeLongerIsAnnouncedAgainWhenItRunsOut() {
        val due = started().rode(ride("a", 801.0))
        val longer = due.announced(due.outstanding(today), today).edit(CHAIN) { it.copy(everyMeters = 2_000_000.0) }.settled(today)
        assertEquals(MaintenanceLevel.DUE, longer.rode(ride("a", 2_000.0)).unannounced(today)[CHAIN])
    }

    @Test
    fun aTaskDoneWhileTheNoticeWasPostedIsNotSilenced() {
        val due = started().rode(ride("a", 801.0))
        val levels = due.outstanding(today)
        assertEquals(MaintenanceLevel.OK, due.markDone(CHAIN, today).announced(levels, today).task(CHAIN).announced)
    }

    @Test
    fun nothingIsOutstandingWhileSwitchedOff() {
        val off = started().rode(ride("a", 5_000.0)).copy(enabled = false)
        assertTrue(off.outstanding(today).isEmpty())
        assertNull(off.nextCheck(today))
    }

    @Test
    fun theNextCheckIsTheNextDayALevelChanges() {
        val bike = started()
        val due = today.plusMonths(12)
        assertEquals(due.minusDays(14), bike.nextCheck(today))
        assertEquals(due, bike.nextCheck(due.minusDays(14)))
        assertNull(bike.nextCheck(due))
    }
}
