package com.opensab.app.source.maintenance

import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.maintenance.OdometerLedger
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.logging.Log
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.vehicle.VehicleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime

/**
 * **Owner of the maintenance notice and its channel**, and the one that keeps each bike's odometer up
 * with the ride log. Started once by the application.
 *
 * It only ever posts on the phone, and never with a session alive: the end of a session arms an
 * inexact alarm [SETTLE_MILLIS] later, so a dropped link or a stop for petrol does not count as
 * having parked. The same alarm then waits for the next date. No bike switched on, no alarm.
 */
class MaintenanceReminder(
    private val store: MaintenanceStore,
    private val library: RideLibrary,
    private val vehicles: VehicleRepository,
    private val sessions: SabSessions,
    private val poster: Poster,
    private val alarm: Alarm,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {

    /** The Android side of the notice; one notice per bike, replaced by the next. */
    interface Poster {
        fun createChannel()
        fun canPost(): Boolean

        /** False if the system refused it. */
        fun post(address: String, bikeName: String, tasks: Map<MaintenanceKind, MaintenanceLevel>): Boolean
        fun cancel(address: String)
    }

    /** A single alarm that calls [check]: setting it replaces the previous one. */
    interface Alarm {
        fun set(atMillis: Long)
        fun cancel()
    }

    private val checking = Mutex()

    fun start() {
        poster.createChannel()
        scope.launch {
            // The list is empty until the store has read the disk, which would look like a wiped log.
            library.flush()
            library.rides.collect { guarded("odometer") { reconcile() } }
        }
        scope.launch {
            combine(sessions.state.map { it.isParked() }, store.bikes.map(::relevant)) { parked, bikes -> parked to bikes }
                .distinctUntilChanged()
                .collect { (parked, bikes) ->
                    guarded("alarm") {
                        when {
                            bikes.isEmpty() -> alarm.cancel()
                            parked -> alarm.set(clock.millis() + SETTLE_MILLIS)
                        }
                    }
                }
        }
        scope.launch {
            // What the rider has just dealt with leaves the shade at once.
            store.bikes.collect { bikes ->
                guarded("cancel") {
                    bikes.filterValues { it.outstanding(today()).isEmpty() }.keys.forEach(poster::cancel)
                }
            }
        }
    }

    /** Posts what the rider has not been told yet, if parked, and arms the alarm for the next date. */
    suspend fun check() = checking.withLock {
        if (store.bikes.first().values.none { it.enabled }) return@withLock
        library.flush()
        reconcile()
        // The end of the session arms the alarm again.
        if (!sessions.state.value.isParked()) return@withLock
        val today = today()
        val paired = vehicles.getAllVehicles()
        for (vehicle in paired) {
            store.update(vehicle.macAddress) { it?.settled(today) }
            val bike = store.bikes.first()[vehicle.macAddress] ?: continue
            if (bike.unannounced(today).isEmpty()) continue
            if (!poster.canPost()) {
                Log.i("Maintenance is due, no notice: notifications not allowed")
                continue
            }
            val tasks = bike.outstanding(today)
            // Asked again right before posting: a ride may have started while the log was read.
            if (!sessions.state.value.isParked()) return@withLock
            if (poster.post(vehicle.macAddress, vehicle.displayName, tasks)) {
                store.update(vehicle.macAddress) { it?.announced(tasks, today) }
            }
        }
        val bikes = store.bikes.first()
        paired.mapNotNull { bikes[it.macAddress]?.nextCheck(today) }.minOrNull()?.let { day ->
            alarm.set(day.atTime(NOTICE_TIME).atZone(clock.zone).toInstant().toEpochMilli())
        }
    }

    private suspend fun reconcile() {
        for (address in store.bikes.first().keys) {
            store.update(address) { it?.reconcile(address, library.rides.value) }
        }
    }

    /** What can change when a notice is owed, without what [check] itself writes. */
    private fun relevant(bikes: Map<String, BikeMaintenance>): Map<String, BikeMaintenance> =
        bikes.filterValues { it.enabled }.mapValues { (_, bike) ->
            bike.copy(ledger = OdometerLedger(), tasks = bike.tasks.map { it.copy(announced = MaintenanceLevel.OK) })
        }

    private fun today(): LocalDate = LocalDate.now(clock)

    private fun SabSessionState.isParked(): Boolean = this is SabSessionState.Disconnected || this is SabSessionState.Error

    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(failure, "Maintenance reminder failed on %s", what)
        }
    }

    companion object {
        const val CHANNEL_ID = "maintenance"
        const val EXTRA_OPEN_MAINTENANCE = "com.opensab.extra.OPEN_MAINTENANCE"
        const val SETTLE_MILLIS = 3 * 60_000L

        /** Dates are announced in the morning, not at midnight. */
        val NOTICE_TIME: LocalTime = LocalTime.of(10, 0)
    }
}
