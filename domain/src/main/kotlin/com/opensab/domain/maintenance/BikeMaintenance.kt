package com.opensab.domain.maintenance

import com.opensab.domain.ride.store.RideDocument
import kotlinx.serialization.Serializable
import java.time.LocalDate

/** What is looked after, with the intervals a rider starts from and how long before a date it warns. */
enum class MaintenanceKind(val defaultMeters: Double?, val defaultMonths: Int?, val warnDays: Long) {
    CHAIN(800_000.0, null, 7),
    OIL(10_000_000.0, 12, 14),
    TIRES(12_000_000.0, null, 14),

    /** The roadworthiness test. Its date is on the bike's papers, so none is ever guessed. */
    INSPECTION(null, 24, 30),
}

/** Ordered: a later level is more urgent. */
enum class MaintenanceLevel { OK, SOON, DUE }

/** One task of one bike. Distances are odometer metres, dates are epoch days. */
@Serializable
data class MaintenanceTask(
    val kind: MaintenanceKind,
    val enabled: Boolean = true,
    val everyMeters: Double? = null,
    val everyMonths: Int? = null,
    val dueEpochDay: Long? = null,
    val doneAtMeters: Double = 0.0,
    /** When it was last done, or when counting started; null when nobody knows. */
    val doneEpochDay: Long? = null,
    /** The highest level the rider has already been told about. */
    val announced: MaintenanceLevel = MaintenanceLevel.OK,
)

/** What is left; negative once overdue, null when the task has no such limit. */
data class TaskStatus(val level: MaintenanceLevel, val metersLeft: Double?, val daysLeft: Long?)

/** The maintenance of one motorcycle. Off until the rider turns it on. Pure: every change is a copy. */
@Serializable
data class BikeMaintenance(
    val enabled: Boolean = false,
    val ledger: OdometerLedger = OdometerLedger(),
    /** Real odometer minus [ledger]; null until the rider types a reading. */
    val offsetMeters: Double? = null,
    val tasks: List<MaintenanceTask> = emptyList(),
) {
    val odometerMeters: Double get() = (offsetMeters ?: 0.0) + ledger.totalMeters

    fun task(kind: MaintenanceKind): MaintenanceTask = tasks.firstOrNull { it.kind == kind } ?: MaintenanceTask(kind, enabled = false)

    fun reconcile(address: String, log: List<RideDocument>): BikeMaintenance = copy(ledger = ledger.reconcile(address, log))

    /**
     * The rider's own reading. The first one only says where the odometer stands; a later one also
     * adds the distance the log missed. No service is ever left ahead of the odometer, or a mistyped
     * reading would silence its reminder for good.
     */
    fun withReading(meters: Double): BikeMaintenance {
        val shift = if (offsetMeters == null) meters - odometerMeters else 0.0
        return copy(
            offsetMeters = meters - ledger.totalMeters,
            tasks = tasks.map { it.copy(doneAtMeters = minOf(it.doneAtMeters + shift, meters)) },
        )
    }

    fun markDone(kind: MaintenanceKind, today: LocalDate): BikeMaintenance = change(kind) {
        it.copy(
            doneAtMeters = odometerMeters,
            doneEpochDay = today.toEpochDay(),
            dueEpochDay = it.everyMonths?.let { months -> today.plusMonths(months.toLong()).toEpochDay() },
            announced = MaintenanceLevel.OK,
        )
    }

    /** New months move the date they lead to, unless the rider changed the date in the same edit. */
    fun edit(kind: MaintenanceKind, transform: (MaintenanceTask) -> MaintenanceTask): BikeMaintenance = change(kind) { old ->
        val new = transform(old)
        val done = new.doneEpochDay
        val months = new.everyMonths
        val due = if (months != null && done != null && months != old.everyMonths && new.dueEpochDay == old.dueEpochDay) {
            LocalDate.ofEpochDay(done).plusMonths(months.toLong()).toEpochDay()
        } else {
            new.dueEpochDay
        }
        new.copy(kind = kind, dueEpochDay = due, doneAtMeters = minOf(new.doneAtMeters, odometerMeters))
    }

    fun status(kind: MaintenanceKind, today: LocalDate): TaskStatus {
        val task = task(kind)
        val metersLeft = task.everyMeters?.let { it - (odometerMeters - task.doneAtMeters).coerceAtLeast(0.0) }
        val daysLeft = task.dueEpochDay?.let { it - today.toEpochDay() }
        val level = when {
            !task.enabled -> MaintenanceLevel.OK
            metersLeft != null && metersLeft <= 0 || daysLeft != null && daysLeft <= 0 -> MaintenanceLevel.DUE
            metersLeft != null && metersLeft <= minOf(task.everyMeters * WARN_FRACTION, WARN_METERS) -> MaintenanceLevel.SOON
            daysLeft != null && daysLeft <= kind.warnDays -> MaintenanceLevel.SOON
            else -> MaintenanceLevel.OK
        }
        return TaskStatus(level, metersLeft, daysLeft)
    }

    /** Every task due or nearly due. */
    fun outstanding(today: LocalDate): Map<MaintenanceKind, MaintenanceLevel> =
        if (!enabled) emptyMap() else tasks.associate { it.kind to status(it.kind, today).level }.filterValues { it != MaintenanceLevel.OK }

    /** The outstanding tasks the rider has not been told about at their present level. */
    fun unannounced(today: LocalDate): Map<MaintenanceKind, MaintenanceLevel> =
        outstanding(today).filter { (kind, level) -> level > task(kind).announced }

    /** Records that [levels] reached the rider; a task restarted meanwhile is not marked. */
    fun announced(levels: Map<MaintenanceKind, MaintenanceLevel>, today: LocalDate): BikeMaintenance = copy(
        tasks = tasks.map { task ->
            val told = levels[task.kind] ?: return@map task
            task.copy(announced = minOf(told, status(task.kind, today).level))
        }
    )

    /** Forgets announcements above the present level, so a task put off is announced again. */
    fun settled(today: LocalDate): BikeMaintenance =
        copy(tasks = tasks.map { it.copy(announced = minOf(it.announced, status(it.kind, today).level)) })

    /** The next day on which the calendar alone changes a level. */
    fun nextCheck(today: LocalDate): LocalDate? {
        if (!enabled) return null
        return tasks.filter { it.enabled }
            .mapNotNull { task -> task.dueEpochDay?.let(LocalDate::ofEpochDay)?.let { listOf(it.minusDays(task.kind.warnDays), it) } }
            .flatten()
            .filter { it > today }
            .minOrNull()
    }

    private fun change(kind: MaintenanceKind, transform: (MaintenanceTask) -> MaintenanceTask): BikeMaintenance =
        copy(tasks = tasks.filter { it.kind != kind } + transform(task(kind))).sorted()

    private fun sorted() = copy(tasks = tasks.sortedBy { it.kind })

    companion object {
        private const val WARN_FRACTION = 0.1
        private const val WARN_METERS = 500_000.0

        /** Turned on for the first time: everything counts from today, whatever the log already holds. */
        fun start(address: String, log: List<RideDocument>, today: LocalDate): BikeMaintenance {
            val ledger = OdometerLedger().reconcile(address, log)
            return BikeMaintenance(
                enabled = true,
                ledger = ledger,
                tasks = MaintenanceKind.entries.map { kind ->
                    val guessDate = kind != MaintenanceKind.INSPECTION
                    MaintenanceTask(
                        kind = kind,
                        everyMeters = kind.defaultMeters,
                        everyMonths = kind.defaultMonths,
                        dueEpochDay = kind.defaultMonths?.takeIf { guessDate }?.let { today.plusMonths(it.toLong()).toEpochDay() },
                        doneAtMeters = ledger.totalMeters,
                        doneEpochDay = today.toEpochDay().takeIf { guessDate },
                    )
                },
            )
        }
    }
}
