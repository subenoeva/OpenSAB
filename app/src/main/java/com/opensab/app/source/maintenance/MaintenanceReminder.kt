package com.opensab.app.source.maintenance

import com.opensab.domain.autoconnect.AclPresence
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.BootTime
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.MaintenanceLevel
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.maintenance.OdometerLedger
import com.opensab.domain.maintenance.ParkedRule
import com.opensab.domain.maintenance.RidingMark
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.logging.Log
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.vehicle.VehicleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
 * It only ever posts on the phone, and only once [ParkedRule] takes the bike for parked: losing the
 * link is not parking. Any sign of riding, which is a session, a recording or a paired motorcycle
 * linked to the phone, is kept in [store] so the wait survives the process. An inexact alarm waits
 * for it, and then for the next date. No bike switched on, no alarm.
 */
class MaintenanceReminder(
    private val store: MaintenanceStore,
    private val library: RideLibrary,
    private val vehicles: VehicleRepository,
    private val sessions: SabSessions,
    private val live: StateFlow<LiveRide?>,
    private val links: AclPresence,
    /** The app is in front of the rider, maybe on the handlebar: the notice can wait. */
    private val appOnScreen: () -> Boolean,
    private val poster: Poster,
    private val alarm: Alarm,
    /** Only for dates: anyone can set it. */
    private val clock: Clock,
    private val bootTime: () -> BootTime,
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
        /** After this much time, whatever the phone's clock is set to. */
        fun after(delayMillis: Long)

        /** At a date and time of the phone's clock. */
        fun at(wallMillis: Long)
        fun cancel()
    }

    private val checking = Mutex()
    private val marking = Mutex()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val riding: Flow<Boolean> = combine(
        sessions.state.map { it.isOpen() },
        live.map { it != null },
        vehicles.vehiclesFlow.map { paired -> paired.map { it.macAddress } }.distinctUntilChanged().flatMapLatest { addresses ->
            if (addresses.isEmpty()) flowOf(false) else combine(addresses.map(links::linked)) { linked -> linked.any { it } }
        },
    ) { session, recording, linked -> session || recording || linked }.distinctUntilChanged()

    fun start() {
        poster.createChannel()
        scope.launch {
            // The list is empty until the store has read the disk, which would look like a wiped log.
            library.flush()
            combine(library.rides, library.pendingMileage) { _, _ -> }.collect { guarded("odometer") { reconcile() } }
        }
        scope.launch {
            var known: Boolean? = null
            combine(riding, store.bikes.map(::relevant)) { riding, bikes -> riding to bikes }
                .distinctUntilChanged()
                .collect { (riding, bikes) ->
                    guarded("alarm") {
                        // A new process that finds nobody riding leaves the mark of the last one alone.
                        if (riding || known == true) marking.withLock { store.setRidingMark(RidingMark(riding, bootTime())) }
                        known = riding
                        when {
                            bikes.isEmpty() -> alarm.cancel()
                            !riding -> leftToWait()?.let { alarm.after(maxOf(it, SETTLE_MILLIS)) }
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
        // Null while riding: the end of it arms the alarm again.
        val left = leftToWait() ?: return@withLock
        if (left > 0) {
            alarm.after(left)
            return@withLock
        }
        if (appOnScreen()) {
            alarm.after(ON_SCREEN_RETRY_MILLIS)
            return@withLock
        }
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
            if (riding.first() || appOnScreen()) return@withLock
            if (poster.post(vehicle.macAddress, vehicle.displayName, tasks)) {
                store.update(vehicle.macAddress) { it?.announced(tasks, today) }
            }
        }
        val bikes = store.bikes.first()
        paired.mapNotNull { bikes[it.macAddress]?.nextCheck(today) }.minOrNull()?.let { day ->
            alarm.at(day.atTime(NOTICE_TIME).atZone(clock.zone).toInstant().toEpochMilli())
        }
    }

    /** Until the bike is taken for parked, or null while riding. A mark that says nothing starts the wait over. */
    private suspend fun leftToWait(): Long? = marking.withLock {
        if (riding.first()) return@withLock null
        val now = bootTime()
        val sinceLastFix = library.rides.value.mapNotNull { it.summary?.endMillis }.map { clock.millis() - it }.filter { it >= 0 }.minOrNull()
        ParkedRule.remaining(store.ridingMark(), sinceLastFix, now) ?: run {
            store.setRidingMark(RidingMark(active = false, at = now))
            ParkedRule.QUIET_MILLIS
        }
    }

    private suspend fun reconcile() {
        // Read before anything else: what leaves the log from here on stays pending for the next time.
        val pending = library.pendingMileage.value
        for (address in store.bikes.first().keys) {
            store.update(address) { it?.reconcile(address, library.rides.value, pending) }
        }
        // Only now that every bike has it on disk. A bike never set up will count from a later day.
        if (pending.isNotEmpty()) library.submit(RideCommand.MileageTaken(pending))
    }

    /** What can change when a notice is owed, without what [check] itself writes. */
    private fun relevant(bikes: Map<String, BikeMaintenance>): Map<String, BikeMaintenance> =
        bikes.filterValues { it.enabled }.mapValues { (_, bike) ->
            bike.copy(ledger = OdometerLedger(), tasks = bike.tasks.map { it.copy(announced = MaintenanceLevel.OK) })
        }

    private fun today(): LocalDate = LocalDate.now(clock)

    private fun SabSessionState.isOpen(): Boolean = this is SabSessionState.Connecting || this is SabSessionState.Connected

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
        const val ON_SCREEN_RETRY_MILLIS = 15 * 60_000L

        /** Dates are announced in the morning, not at midnight. */
        val NOTICE_TIME: LocalTime = LocalTime.of(10, 0)
    }
}
