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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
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

        /** True if the notice was still up: neither opened nor swiped away. */
        fun cancel(address: String): Boolean
    }

    /** A single alarm that calls [check]: setting it replaces the previous one. */
    interface Alarm {
        /** After this much time, whatever the phone's clock is set to. [failures] goes back to [check]. */
        fun after(delayMillis: Long, failures: Int = 0)

        /** At a date and time of the phone's clock. */
        fun at(wallMillis: Long)
        fun cancel()
    }

    private val checking = Mutex()

    /** Held to write the mark, to post and to set the alarm. Never needed to take a notice away: whoever holds it may be waiting for the disk. */
    private val deciding = Mutex()

    /**
     * The last sign of riding this process has seen, null if none. Updated without waiting for
     * anything, and ahead of [store]: a slow or failing disk never hides a ride.
     */
    private val seen = MutableStateFlow<RidingMark?>(null)

    /** Checks failed in a row, this process's or, through the alarm, earlier ones'. */
    @Volatile
    private var failures = 0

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
            riding.collect { riding ->
                // A new process that finds nobody riding leaves the mark of the last one alone.
                if (riding || seen.value != null) seen.value = RidingMark(riding, bootTime())
                // On its own, as this never waits. One being posted right now is taken away by [postOwed].
                if (riding) scope.launch { guarded("withdraw") { withdraw() } }
            }
        }
        scope.launch {
            combine(seen, store.bikes.map(::relevant).distinctUntilChanged()) { _, bikes -> bikes }.collect { bikes ->
                guarded("alarm") {
                    deciding.withLock {
                        val left = leftToWait()
                        if (bikes.isEmpty()) alarm.cancel() else left?.let { alarm.after(maxOf(it, SETTLE_MILLIS, retryMillis()), failures) }
                    }
                }
            }
        }
        scope.launch {
            // What the rider has just dealt with leaves the shade at once.
            store.bikes.collectLatest { bikes ->
                guarded("cancel") {
                    cancelEach(dealtWith(bikes))
                    // Again once nothing is being posted, by what is stored then.
                    deciding.withLock { cancelEach(dealtWith(store.bikes.first())) }
                }
            }
        }
    }

    /** Posts what the rider has not been told yet, if parked, and arms the alarm for the next date. */
    suspend fun check(failures: Int = 0) = checking.withLock {
        this.failures = failures
        var finished = false
        try {
            lookAndPost()
            finished = true
        } finally {
            this.failures = if (finished) 0 else failures + 1
            // Failed or ran out of time: what is owed is not forgotten.
            if (!finished) alarm.after(retryMillis(), this.failures)
        }
    }

    /** 0 with no failure, then twice as long each time and never longer than the wait after a ride. */
    private fun retryMillis(): Long =
        if (failures == 0) 0 else minOf(RETRY_MILLIS shl minOf(failures - 1, 10), ParkedRule.QUIET_MILLIS)

    /** The notices still up when a ride starts leave the shade, all before anything is written, and are owed again after it. */
    private suspend fun withdraw() {
        val unread = cancelEach(store.bikes.first().keys)
        // After the check has noted what it posted, or it would undo this.
        for (address in unread) {
            guarded("withdrawal") { deciding.withLock { store.update(address) { it?.withdrawn() } } }
        }
    }

    /** The ones that were still up. One that fails does not stop the others. */
    private suspend fun cancelEach(addresses: Set<String>): List<String> = addresses.filter { address ->
        var up = false
        guarded("cancel") { up = poster.cancel(address) }
        up
    }

    private fun dealtWith(bikes: Map<String, BikeMaintenance>): Set<String> =
        bikes.filterValues { it.outstanding(today()).isEmpty() }.keys

    private suspend fun lookAndPost() {
        val looked = relevant(store.bikes.first())
        if (looked.isEmpty()) return
        library.flush()
        reconcile()
        val today = today()
        for (vehicle in vehicles.getAllVehicles()) {
            val address = vehicle.macAddress
            store.update(address) { it?.settled(today) }
            deciding.withLock {
                // Noted before anyone can withdraw it, or the withdrawal would be forgotten.
                postOwed(address, today)?.let { told -> store.update(address) { it?.announced(told, today) } }
            }
        }
        deciding.withLock {
            if (!mayPostNow()) return
            val bikes = store.bikes.first()
            // Changed while this was looking at them: look again.
            if (relevant(bikes) != looked) return alarm.after(SETTLE_MILLIS)
            vehicles.getAllVehicles().mapNotNull { bikes[it.macAddress]?.nextCheck(today) }.minOrNull()?.let { day ->
                alarm.at(day.atTime(NOTICE_TIME).atZone(clock.zone).toInstant().toEpochMilli())
            }
        }
    }

    /**
     * The whole rule, every time: no sign of riding, the wait over and the app not in front. If not,
     * leaves the alarm set for when to ask again. Call with [deciding] held.
     */
    private suspend fun mayPostNow(): Boolean {
        // Null while riding: the end of it arms the alarm again.
        val left = leftToWait() ?: return false
        when {
            left > 0 -> alarm.after(left)
            appOnScreen() -> alarm.after(RETRY_MILLIS)
            else -> return true
        }
        return false
    }

    /** Null if nothing was posted. */
    private suspend fun postOwed(address: String, today: LocalDate): Map<MaintenanceKind, MaintenanceLevel>? {
        val allowed = poster.canPost()
        if (!mayPostNow()) return null
        val sign = seen.value
        // Read after the rule, which can wait for the disk: a task done meanwhile is not announced.
        val bike = store.bikes.first()[address] ?: return null
        val vehicle = vehicles.getAllVehicles().firstOrNull { it.macAddress == address } ?: return null
        if (bike.unannounced(today).isEmpty()) return null
        if (!allowed) {
            Log.i("Maintenance is due, no notice: notifications not allowed")
            return null
        }
        val tasks = bike.outstanding(today)
        // A ride seen during those reads stops it here.
        if (seen.value != sign || !poster.post(address, vehicle.displayName, tasks)) return null
        // One seen while posting may have withdrawn too early to find it. A later one will find it.
        if (seen.value != sign) {
            poster.cancel(address)
            return null
        }
        return tasks
    }

    /** Until the bike is taken for parked, or null while riding. Call with [deciding] held. */
    private suspend fun leftToWait(): Long? {
        seen.value?.let { keep(it) }
        val stored = store.ridingMark()
        if (riding.first()) return null
        // From here to the answer nothing suspends. A ride that came and went meanwhile is in [seen].
        val last = seen.value
        if (last?.active == true) return null
        val now = bootTime()
        val sinceLastFix = library.rides.value.mapNotNull { it.summary?.endMillis }.map { clock.millis() - it }.filter { it >= 0 }.minOrNull()
        ParkedRule.remaining(last ?: stored, sinceLastFix, now)?.let { return it }
        // The mark says nothing about how long it has been: the wait starts over.
        keep(RidingMark(active = false, at = now))
        return ParkedRule.QUIET_MILLIS
    }

    /** A mark that cannot be written only matters to the next process, and is tried again every time. */
    private suspend fun keep(mark: RidingMark) = guarded("riding mark") {
        if (store.ridingMark() != mark) store.setRidingMark(mark)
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
        const val RETRY_MILLIS = 15 * 60_000L

        /** Dates are announced in the morning, not at midnight. */
        val NOTICE_TIME: LocalTime = LocalTime.of(10, 0)
    }
}
