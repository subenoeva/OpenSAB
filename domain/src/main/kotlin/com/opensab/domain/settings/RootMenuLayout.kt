package com.opensab.domain.settings

/**
 * The entries of the cluster's root carousel, by name only: the engine's `RootMenuItem` carries
 * the icon and colours, so the domain can order and hide entries without knowing how they paint.
 */
enum class RootMenuEntry { WEATHER, NAVIGATION, CALL, MESSAGE, MUSIC, VOLUME, RIDE, GARAGE }

/**
 * What the carousel offers before the rider touches anything. [RootMenuEntry.GARAGE] is left out: it
 * is opt-in and exists only while there are actions to fire, see [rootMenuRows].
 */
val FACTORY_ROOT_MENU: List<RootMenuEntry> = RootMenuEntry.entries - RootMenuEntry.GARAGE

data class RootMenuRow(val entry: RootMenuEntry, val visible: Boolean)

/**
 * Names and not enums are stored because `DataStoreSettingsRepository` answers any decoding
 * failure with the defaults: one unknown enum value would wipe every setting. Unknown names are
 * dropped, duplicates keep their first place, missing entries are appended, and a list with
 * nothing visible gets its first factory entry back, never the opt-in garage.
 *
 * @param available the entries that can be offered at all.
 */
fun resolveRootMenu(
    order: List<String>,
    hidden: Set<String>,
    available: List<RootMenuEntry> = FACTORY_ROOT_MENU
): List<RootMenuRow> {
    val byName = available.associateBy { it.name }
    val ordered = (order.mapNotNull { byName[it] } + available).distinct()
    val rows = ordered.map { RootMenuRow(it, visible = it.name !in hidden) }
    if (rows.any { it.visible }) return rows
    val fallback = ordered.first { it in FACTORY_ROOT_MENU }
    return rows.map { it.copy(visible = it.entry == fallback) }
}

/**
 * The carousel these settings describe: the ride only while rides are logged, the garage only while
 * there are actions. The garage entry is opt-in, so its visibility is its own switch and not the
 * absence of a hidden name, which would show it to everyone after an update.
 */
fun AppSettings.rootMenuRows(): List<RootMenuRow> {
    val available = RootMenuEntry.entries.filter { entry ->
        when (entry) {
            RootMenuEntry.RIDE -> rides.enabled
            RootMenuEntry.GARAGE -> garage.actions.isNotEmpty()
            else -> true
        }
    }
    val garageName = RootMenuEntry.GARAGE.name
    val hidden = if (garage.inRootMenu) rootMenuHidden - garageName else rootMenuHidden + garageName
    return resolveRootMenu(rootMenuOrder, hidden, available)
}

fun List<RootMenuRow>.visibleEntries(): List<RootMenuEntry> = filter { it.visible }.map { it.entry }

fun List<RootMenuRow>.moved(from: Int, to: Int): List<RootMenuRow> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/** False only for the last visible entry: the carousel is never empty. */
fun List<RootMenuRow>.canHide(entry: RootMenuEntry): Boolean =
    count { it.visible } > 1 || none { it.entry == entry && it.visible }

fun List<RootMenuRow>.toggled(entry: RootMenuEntry): List<RootMenuRow> {
    val row = firstOrNull { it.entry == entry } ?: return this
    if (row.visible && !canHide(entry)) return this
    return map { if (it.entry == entry) it.copy(visible = !it.visible) else it }
}

fun AppSettings.withRootMenu(rows: List<RootMenuRow>): AppSettings {
    // No row means the log is off right now: what the rider had chosen for the entry stays as it was.
    val kept = if (rows.none { it.entry == RootMenuEntry.RIDE }) setOf(RootMenuEntry.RIDE.name) else emptySet()
    return copy(
        rootMenuOrder = rows.map { it.entry.name } + rootMenuOrder.filter { it in kept }.distinct(),
        rootMenuHidden = rows.filterNot { it.visible || it.entry == RootMenuEntry.GARAGE }.map { it.entry.name }.toSet() +
            rootMenuHidden.filter { it in kept },
        // No row means no actions right now, not a rider who switched the entry off.
        garage = rows.firstOrNull { it.entry == RootMenuEntry.GARAGE }
            ?.let { garage.copy(inRootMenu = it.visible) } ?: garage
    )
}
