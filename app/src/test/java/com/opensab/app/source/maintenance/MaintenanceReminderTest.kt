package com.opensab.app.source.maintenance

import com.opensab.app.ui.maintenance.FakeMaintenanceStore
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.BootTime
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.domain.autoconnect.AclPresence
import com.opensab.domain.autoconnect.AutoConnectEvaluator
import com.opensab.domain.maintenance.ParkedRule
import com.opensab.domain.maintenance.RidingMark
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.SegmentMileage
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class MaintenanceReminderTest {

    private val address = "02:00:00:00:00:01"
    private val today = LocalDate.of(2026, 3, 1)
    private val now = Instant.parse("2026-03-01T18:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private val riding = SabSessionState.Connecting(ConnectionStep.STARTING_ADAPTERS)

    private class Library : RideLibrary {
        override val rides = MutableStateFlow<List<RideDocument>>(emptyList())
        override val saved = MutableSharedFlow<RideDocument>()
        val ready = CompletableDeferred<Unit>()
        override suspend fun load(rideId: String): LoadedRide? = null
        override suspend fun flush() = ready.await()
        override val pendingMileage = MutableStateFlow<List<SegmentMileage>>(emptyList())
        override fun submit(command: RideCommand) {
            if (command is RideCommand.MileageTaken) pendingMileage.value -= command.taken.toSet()
        }
    }

    private class Poster : MaintenanceReminder.Poster {
        var allowed = true
        val posted = mutableListOf<Pair<String, Map<MaintenanceKind, MaintenanceLevel>>>()
        override fun createChannel() = Unit
        var whileAsked: () -> Unit = {}
        override fun canPost(): Boolean {
            whileAsked()
            return allowed
        }

        /** What is in the shade now. */
        val up = mutableSetOf<String>()
        var whilePosting: () -> Unit = {}
        var failingToCancel: String? = null
        override fun post(address: String, bikeName: String, tasks: Map<MaintenanceKind, MaintenanceLevel>): Boolean {
            whilePosting()
            up += address
            return posted.add(bikeName to tasks)
        }
        override fun cancel(address: String): Boolean {
            if (address == failingToCancel) throw IllegalStateException("The system did not answer")
            return up.remove(address)
        }
    }

    private class Alarm : MaintenanceReminder.Alarm {
        /** Left to wait, or null when it waits for a date or for nothing. */
        var after: Long? = null
        var date: Long? = null
        var failures = 0
        override fun after(delayMillis: Long, failures: Int) {
            after = delayMillis
            this.failures = failures
            date = null
        }
        override fun at(wallMillis: Long) {
            after = null
            date = wallMillis
        }
        override fun cancel() {
            after = null
            date = null
        }
    }

    private val library = Library()
    private val poster = Poster()
    private val alarm = Alarm()
    private val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    private val vehicles = InMemoryVehicleRepository()
    private val live = MutableStateFlow<LiveRide?>(null)
    private val links = AclPresence()
    private var onScreen = false
    private var whileScreenAsked: () -> Unit = {}

    private var boot = "boot-1"

    /** Real time passed since the test began; the wall clock follows it unless a test sets it apart. */
    private var passed = 0L

    private fun pass(millis: Long) {
        passed = millis
        clock.at = now + millis
    }

    private inner class MovingClock : Clock() {
        var at = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(at)
    }

    private val clock = MovingClock()

    private fun ride(id: String, km: Double) =
        RideDocument(id, vehicleAddress = address, segmentIds = listOf("s$id"), mileage = listOf(SegmentMileage("s$id", address, km * 1_000, now)))

    private suspend fun TestScope.started(store: FakeMaintenanceStore, paired: Boolean = true, ready: Boolean = true): MaintenanceReminder {
        if (paired) {
            val info = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.TYPE_B, 3, "RH10", DestinationId.EU)
            vehicles.saveVehicle(KnownVehicle(macAddress = address, displayName = "CB650R", vehicleInfo = info))
        }
        if (ready) library.ready.complete(Unit)
        val reminder = MaintenanceReminder(
            store, library, vehicles, object : SabSessions { override val state = session }, live, links, { whileScreenAsked(); onScreen }, poster, alarm, clock, { BootTime(boot, 100 * hour + passed) }, backgroundScope,
        )
        reminder.start()
        runCurrent()
        return reminder
    }

    /** Switched on, and last ridden long ago. */
    private fun on() = FakeMaintenanceStore(address to BikeMaintenance.start(today, now)).apply { mark = RidingMark(false, BootTime(boot, 76 * hour)) }

    @Test
    fun withNothingSwitchedOnThereIsNoAlarmAndNoNotice() = runTest {
        val reminder = started(FakeMaintenanceStore())
        library.rides.value = listOf(ride("a", 9_000.0))
        reminder.check()
        assertNull(alarm.after)
        assertNull(alarm.date)
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun losingTheLinkMidRideDoesNotPost() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        session.value = riding
        runCurrent()
        reminder.check()
        assertTrue("never while a session is alive", poster.posted.isEmpty())

        session.value = SabSessionState.Error(IllegalStateException("link lost"))
        runCurrent()
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        for (later in listOf(0L, MaintenanceReminder.SETTLE_MILLIS, hour, ParkedRule.QUIET_MILLIS - 1)) {
            pass(later)
            reminder.check()
            assertTrue("a lost link is not a parked bike", poster.posted.isEmpty())
            assertEquals(ParkedRule.QUIET_MILLIS - later, alarm.after)
        }
        pass(ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals(listOf("CB650R" to mapOf(MaintenanceKind.CHAIN to MaintenanceLevel.DUE)), poster.posted)
    }

    /** Holds the check at its next write until the test lets it go on. */
    private suspend fun TestScope.checkHeldWhile(store: FakeMaintenanceStore, reminder: MaintenanceReminder, meanwhile: suspend () -> Unit) {
        val gate = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        // The first write only brings the counter up to date; the second is the last one before the notice.
        store.beforeUpdate = { store.beforeUpdate = { held.complete(Unit); gate.await() } }
        val check = backgroundScope.launch { reminder.check() }
        runCurrent()
        assertTrue(held.isCompleted)
        meanwhile()
        runCurrent()
        gate.complete(Unit)
        check.join()
        runCurrent()
    }

    private fun TestScope.rideAndStop() {
        session.value = riding
        runCurrent()
        session.value = SabSessionState.Disconnected
        runCurrent()
    }

    @Test
    fun aRideThatCameAndWentDuringTheCheckStartsTheWaitOver() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        checkHeldWhile(store, reminder) {
            rideAndStop()
            assertEquals(RidingMark(false, BootTime(boot, 100 * hour)), store.mark)
            assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        }
        assertTrue(poster.posted.isEmpty())
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        pass(ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun aRideThatCameAndWentWhileTheMarkWasBeingReadCountsToo() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        store.afterMarkRead = { gate.await() }
        val check = backgroundScope.launch { reminder.check() }
        runCurrent()
        rideAndStop()
        gate.complete(Unit)
        check.join()
        runCurrent()
        assertTrue(poster.posted.isEmpty())
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
    }

    @Test
    fun aCheckWithNothingToSayDoesNotReplaceTheWaitOfARideThatCameAndWent() = runTest {
        val store = on()
        val reminder = started(store)
        checkHeldWhile(store, reminder) { rideAndStop() }
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        assertNull(alarm.date)
    }

    @Test
    fun aChangeMadeDuringTheCheckIsLookedAtSoon() = runTest {
        val store = on()
        val reminder = started(store)
        checkHeldWhile(store, reminder) {
            store.state.value = store.state.value.mapValues { (_, bike) -> bike.edit(MaintenanceKind.INSPECTION) { it.copy(dueEpochDay = today.toEpochDay() + 1) } }
        }
        // Whether or not this check got to say it, another one follows.
        assertEquals(MaintenanceReminder.SETTLE_MILLIS, alarm.after)
    }

    @Test
    fun aRideWhoseMarkCouldNotBeWrittenStillStartsTheWaitOver() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        store.markFailing = true
        rideAndStop()
        store.markFailing = false
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        assertEquals("written as soon as it can be", RidingMark(false, BootTime(boot, 100 * hour)), store.mark)
    }

    @Test
    fun aTaskDoneRightBeforeTheNoticeIsNotAnnounced() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        poster.whileAsked = { store.state.value = store.state.value.mapValues { (_, bike) -> bike.markDone(MaintenanceKind.CHAIN, today) } }
        reminder.check()
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun aNoticeCrossedByASessionThatOpensGoesAwayAndIsStillOwed() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        whileScreenAsked = { session.value = riding }
        reminder.check()
        whileScreenAsked = {}
        runCurrent()
        assertTrue(poster.up.isEmpty())

        session.value = SabSessionState.Disconnected
        runCurrent()
        pass(ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals(setOf(address), poster.up)
    }

    @Test
    fun openingASessionTakesAwayANoticeAndOnlyOneStillUnreadComesBack() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        assertEquals(setOf(address), poster.up)
        rideAndStop()
        assertTrue(poster.up.isEmpty())
        pass(ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals(setOf(address), poster.up)

        poster.up.clear() // Swiped away.
        rideAndStop()
        pass(2 * ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals("told already", 2, poster.posted.size)
    }

    private val other = "02:00:00:00:00:02"

    /** Two bikes, each with its notice up. */
    private suspend fun TestScope.twoNotices(): Pair<FakeMaintenanceStore, MaintenanceReminder> {
        val store = on().apply { state.value += other to BikeMaintenance.start(today, now) }
        val info = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.TYPE_B, 3, "RH10", DestinationId.EU)
        vehicles.saveVehicle(KnownVehicle(macAddress = other, displayName = "NT1100", vehicleInfo = info))
        val reminder = started(store)
        library.rides.value = listOf(
            ride("a", 900.0),
            RideDocument("b", vehicleAddress = other, segmentIds = listOf("sb"), mileage = listOf(SegmentMileage("sb", other, 900_000.0, now))),
        )
        runCurrent()
        reminder.check()
        runCurrent()
        assertEquals(setOf(address, other), poster.up)
        return store to reminder
    }

    @Test
    fun openingASessionTakesAwayEveryNoticeThoughAWriteFails() = runTest {
        val (store, reminder) = twoNotices()
        store.beforeUpdate = { throw IOException("No space left") }
        session.value = riding
        runCurrent()
        assertTrue(poster.up.isEmpty())
        session.value = SabSessionState.Disconnected
        runCurrent()
        pass(ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertTrue("the failure of one does not lose the other", other in poster.up)
    }

    @Test
    fun openingASessionTakesAwayEveryNoticeThoughAWriteHangs() = runTest {
        val (store, _) = twoNotices()
        store.beforeUpdate = { CompletableDeferred<Unit>().await() }
        session.value = riding
        runCurrent()
        assertTrue(poster.up.isEmpty())
    }

    @Test
    fun aNoticeThatCannotBeTakenAwayDoesNotKeepTheOthers() = runTest {
        twoNotices()
        poster.failingToCancel = address
        session.value = riding
        runCurrent()
        assertEquals(setOf(address), poster.up)
    }

    /** The check has posted and its note of it hangs. */
    private suspend fun TestScope.postedAndStuckWriting(): FakeMaintenanceStore {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        poster.whilePosting = { store.beforeUpdate = { CompletableDeferred<Unit>().await() } }
        backgroundScope.launch { reminder.check() }
        runCurrent()
        assertEquals(setOf(address), poster.up)
        return store
    }

    @Test
    fun openingASessionDoesNotWaitForTheCheckToWrite() = runTest {
        postedAndStuckWriting()
        session.value = riding
        runCurrent()
        assertTrue(poster.up.isEmpty())
    }

    @Test
    fun doingTheTaskDoesNotWaitForTheCheckToWrite() = runTest {
        val store = postedAndStuckWriting()
        store.state.value = store.state.value.mapValues { (_, bike) -> bike.markDone(MaintenanceKind.CHAIN, today) }
        runCurrent()
        assertTrue(poster.up.isEmpty())
    }

    @Test
    fun aSessionThatOpensWhileTheNoticeIsBeingPostedTakesItAway() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        poster.whilePosting = {
            session.value = riding
            runCurrent()
        }
        reminder.check()
        runCurrent()
        assertTrue(poster.up.isEmpty())
    }

    @Test
    fun aTaskDoneWhileTheMarkIsReadIsNotAnnounced() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 9_900.0))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        store.afterMarkRead = { gate.await() }
        val check = backgroundScope.launch { reminder.check() }
        runCurrent()
        store.update(address) { it?.markDone(MaintenanceKind.CHAIN, today) }
        gate.complete(Unit)
        check.join()
        assertEquals(listOf("CB650R" to mapOf(MaintenanceKind.OIL to MaintenanceLevel.SOON)), poster.posted)
    }

    @Test
    fun aDiskThatKeepsFailingIsTriedLessAndLessEvenIfTheProcessDiesEachTime() = runTest {
        val store = on()
        library.rides.value = listOf(ride("a", 900.0))
        store.failing = true
        val waits = List(8) {
            // Each alarm finds a new process, which sets its own alarm as it starts.
            val failures = alarm.failures
            val reminder = started(store)
            assertTrue(runCatching { reminder.check(failures) }.isFailure)
            runCurrent()
            alarm.after!!
        }
        assertEquals(listOf(15L, 30, 60, 120, 240, 480, 480, 480).map { it * 60_000 }, waits)

        store.failing = false
        started(store).check(alarm.failures)
        assertEquals(1, poster.posted.size)
        onScreen = true
        started(store).check()
        assertEquals(0, alarm.failures)
    }

    @Test
    fun aCheckThatFailsIsTriedAgain() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        runCurrent()
        alarm.cancel()
        store.failing = true
        assertTrue(runCatching { reminder.check() }.isFailure)
        assertEquals(MaintenanceReminder.RETRY_MILLIS, alarm.after)
        store.failing = false
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun movingThePhonesClockDoesNotShortenTheWait() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        session.value = riding
        runCurrent()
        session.value = SabSessionState.Disconnected
        runCurrent()
        for (shift in listOf(9 * hour, 400 * 24 * hour, -9 * hour)) {
            clock.at = now + shift
            reminder.check()
            assertTrue("moved by $shift", poster.posted.isEmpty())
            assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        }
        passed = ParkedRule.QUIET_MILLIS
        clock.at = now - 9 * hour
        reminder.check()
        assertEquals("nor lengthen it", 1, poster.posted.size)
    }

    @Test
    fun restartingThePhoneStartsTheWaitOver() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        // More time on the new boot than the mark had: comparing the two would look like a long wait.
        boot = "boot-2"
        pass(24 * hour)
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
        pass(24 * hour + ParkedRule.QUIET_MILLIS)
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun aRideGoneBeforeTheCounterLooksIsCountedOnceAndLetGo() = runTest {
        val store = on()
        started(store)
        library.pendingMileage.value = listOf(SegmentMileage("gone", address, 700.0, now), SegmentMileage("other", "02:00:00:00:00:07", 900.0, now))
        runCurrent()
        assertEquals(700.0, store.state.value.getValue(address).odometerMeters, 0.001)
        assertTrue(library.pendingMileage.value.isEmpty())
    }

    @Test
    fun distanceThatCouldNotBeStoredStaysPending() = runTest {
        val store = on()
        started(store)
        store.failing = true
        val gone = listOf(SegmentMileage("gone", address, 700.0, now))
        library.pendingMileage.value = gone
        runCurrent()
        assertEquals(gone, library.pendingMileage.value)
        store.failing = false
        library.rides.value = listOf(ride("a", 1.0))
        runCurrent()
        assertEquals(1_700.0, store.state.value.getValue(address).odometerMeters, 0.001)
        assertTrue(library.pendingMileage.value.isEmpty())
    }

    @Test
    fun theLinkComingBackStartsTheWaitOver() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        session.value = riding
        runCurrent()
        session.value = SabSessionState.Disconnected
        runCurrent()
        pass(7 * hour)
        session.value = riding
        runCurrent()
        session.value = SabSessionState.Disconnected
        runCurrent()
        pass(9 * hour)
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(6 * hour, alarm.after)
    }

    @Test
    fun aRecordingOrALinkedBikeIsRidingEvenWithNoSession() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        live.value = LiveRide("x", now, 0.0, LiveRideStatus.RECORDING)
        runCurrent()
        pass(24 * hour)
        reminder.check()
        live.value = null
        links.record(AutoConnectEvaluator.ACTION_ACL_CONNECTED, address)
        runCurrent()
        pass(48 * hour)
        reminder.check()
        links.record(AutoConnectEvaluator.ACTION_ACL_DISCONNECTED, address)
        runCurrent()
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(ParkedRule.QUIET_MILLIS, alarm.after)
    }

    @Test
    fun anotherLinkedDeviceIsNotTheBike() = runTest {
        val reminder = started(on())
        links.record(AutoConnectEvaluator.ACTION_ACL_CONNECTED, "02:00:00:00:00:99")
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun aRecentPositionInTheLogKeepsItWaiting() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0).copy(summary = RideSummary(1, 0, now - hour, 1.0, 1, 1)))
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(7 * hour, alarm.after)
    }

    @Test
    fun aProcessThatDiedWhileRidingWaitsInFullWhenItComesBack() = runTest {
        for (left in listOf(RidingMark(true, BootTime(boot, 0)), null)) {
            val store = on().apply { mark = left }
            val reminder = started(store)
            library.rides.value = listOf(ride("a", 900.0))
            reminder.check()
            assertTrue(poster.posted.isEmpty())
            assertEquals(RidingMark(false, BootTime(boot, 100 * hour)), store.mark)
        }
    }

    @Test
    fun withTheAppOnScreenItWaitsABit() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        onScreen = true
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        assertEquals(MaintenanceReminder.RETRY_MILLIS, alarm.after)
        onScreen = false
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun theSameLevelIsPostedOnce() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun withoutPermissionTheNoticeIsStillOwed() = runTest {
        val reminder = started(on())
        library.rides.value = listOf(ride("a", 900.0))
        poster.allowed = false
        reminder.check()
        assertTrue(poster.posted.isEmpty())
        poster.allowed = true
        reminder.check()
        assertEquals(1, poster.posted.size)
    }

    @Test
    fun aForgottenBikeIsNotAnnounced() = runTest {
        val reminder = started(on(), paired = false)
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun checkingLeavesTheAlarmOnTheMorningOfTheNextDate() = runTest {
        val reminder = started(on())
        assertEquals(MaintenanceReminder.SETTLE_MILLIS, alarm.after)
        reminder.check()
        runCurrent()
        assertEquals(Instant.parse("2027-02-15T10:00:00Z").toEpochMilli(), alarm.date)
    }

    @Test
    fun aRideDeletedAfterwardsStillCounts() = runTest {
        val store = on()
        started(store)
        library.rides.value = listOf(ride("a", 300.0))
        runCurrent()
        library.rides.value = emptyList()
        runCurrent()
        assertEquals(300_000.0, store.state.value.getValue(address).odometerMeters, 0.001)
    }

    @Test
    fun theLogIsNotLookedAtBeforeItHasBeenRead() = runTest {
        val before = BikeMaintenance.start(today, now)
        val store = FakeMaintenanceStore(address to before)
        started(store, ready = false)
        assertEquals(before, store.state.value[address])
        library.rides.value = listOf(ride("a", 300.0))
        runCurrent()
        assertEquals(before, store.state.value[address])
        library.ready.complete(Unit)
        runCurrent()
        assertEquals(300_000.0, store.state.value.getValue(address).odometerMeters, 0.001)
    }

    @Test
    fun doingTheTaskTakesTheNoticeAway() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        runCurrent()
        assertEquals(setOf(address), poster.up)
        store.update(address) { it?.markDone(MaintenanceKind.CHAIN, today) }
        runCurrent()
        assertTrue(poster.up.isEmpty())
    }
}
