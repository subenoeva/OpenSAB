package com.opensab.app.source.maintenance

import com.opensab.app.ui.maintenance.FakeMaintenanceStore
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideLibrary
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class MaintenanceReminderTest {

    private val address = "02:00:00:00:00:01"
    private val today = LocalDate.of(2026, 3, 1)
    private val now = Instant.parse("2026-03-01T18:00:00Z")
    private val riding = SabSessionState.Connecting(ConnectionStep.STARTING_ADAPTERS)

    private class Library : RideLibrary {
        override val rides = MutableStateFlow<List<RideDocument>>(emptyList())
        override val saved = MutableSharedFlow<RideDocument>()
        val ready = CompletableDeferred<Unit>()
        override suspend fun load(rideId: String): LoadedRide? = null
        override suspend fun flush() = ready.await()
        override fun submit(command: RideCommand) = Unit
    }

    private class Poster : MaintenanceReminder.Poster {
        var allowed = true
        val posted = mutableListOf<Pair<String, Map<MaintenanceKind, MaintenanceLevel>>>()
        val cancelled = mutableListOf<String>()
        override fun createChannel() = Unit
        override fun canPost() = allowed
        override fun post(address: String, bikeName: String, tasks: Map<MaintenanceKind, MaintenanceLevel>): Boolean = posted.add(bikeName to tasks)
        override fun cancel(address: String) {
            cancelled += address
        }
    }

    private class Alarm : MaintenanceReminder.Alarm {
        var at: Long? = null
        override fun set(atMillis: Long) {
            at = atMillis
        }
        override fun cancel() {
            at = null
        }
    }

    private val library = Library()
    private val poster = Poster()
    private val alarm = Alarm()
    private val session = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
    private val vehicles = InMemoryVehicleRepository()
    private val settle = now.toEpochMilli() + MaintenanceReminder.SETTLE_MILLIS

    private fun ride(id: String, km: Double) =
        RideDocument(id, vehicleAddress = address, segmentIds = listOf("s$id"), summary = RideSummary(1, 0, 1, km * 1_000, 1, 1))

    private suspend fun TestScope.started(store: FakeMaintenanceStore, paired: Boolean = true, ready: Boolean = true): MaintenanceReminder {
        if (paired) {
            val info = VehicleInformation(1, byteArrayOf(1, 2), SwitchType.TYPE_B, 3, "RH10", DestinationId.EU)
            vehicles.saveVehicle(KnownVehicle(macAddress = address, displayName = "CB650R", vehicleInfo = info))
        }
        if (ready) library.ready.complete(Unit)
        val reminder = MaintenanceReminder(
            store, library, vehicles, object : SabSessions { override val state = session }, poster, alarm, Clock.fixed(now, ZoneOffset.UTC), backgroundScope,
        )
        reminder.start()
        runCurrent()
        return reminder
    }

    private fun on() = FakeMaintenanceStore(address to BikeMaintenance.start(address, emptyList(), today))

    @Test
    fun withNothingSwitchedOnThereIsNoAlarmAndNoNotice() = runTest {
        val reminder = started(FakeMaintenanceStore())
        library.rides.value = listOf(ride("a", 9_000.0))
        reminder.check()
        assertNull(alarm.at)
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun theNoticeWaitsForTheRideToEndAndSettle() = runTest {
        val reminder = started(on())
        session.value = riding
        runCurrent()
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        assertTrue("never while a session is alive", poster.posted.isEmpty())

        alarm.at = null
        session.value = SabSessionState.Disconnected
        runCurrent()
        assertEquals(settle, alarm.at)
        reminder.check()
        assertEquals(listOf("CB650R" to mapOf(MaintenanceKind.CHAIN to MaintenanceLevel.DUE)), poster.posted)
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
        assertEquals(settle, alarm.at)
        reminder.check()
        runCurrent()
        assertEquals(Instant.parse("2027-02-15T10:00:00Z").toEpochMilli(), alarm.at)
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
        val before = BikeMaintenance.start(address, listOf(ride("a", 300.0)), today)
        val store = FakeMaintenanceStore(address to before)
        started(store, ready = false)
        assertEquals(before, store.state.value[address])
        library.rides.value = listOf(ride("a", 300.0))
        library.ready.complete(Unit)
        runCurrent()
        assertEquals(before, store.state.value[address])
    }

    @Test
    fun doingTheTaskTakesTheNoticeAway() = runTest {
        val store = on()
        val reminder = started(store)
        library.rides.value = listOf(ride("a", 900.0))
        reminder.check()
        runCurrent()
        poster.cancelled.clear()
        store.update(address) { it?.markDone(MaintenanceKind.CHAIN, today) }
        runCurrent()
        assertEquals(listOf(address), poster.cancelled)
    }
}
