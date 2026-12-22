package com.opensab.domain.backup

import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.ride.importer.RideImportRules
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideIds
import com.opensab.domain.ride.store.TrackCodec
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException

enum class BackupProblem {
    /** Not a zip, or a zip of something else. */
    NOT_A_BACKUP,

    /** Written by a later version of the app. */
    NEWER_VERSION,
    DAMAGED,
    TOO_LARGE,
}

class BackupException(val problem: BackupProblem, cause: Throwable? = null) : IOException("Backup refused: $problem", cause)

/**
 * ```
 * manifest.json                                what this file is
 * settings.json                                AppSettings without anything sensitive
 * sensitive.json                               only when the rider asked for it
 * rides/<rideId>/ride.json                     title, notes, favourite; the motorcycle only next to sensitive.json
 * rides/<rideId>/<segmentId>/segment.json | track.bin | events.ndjson
 * ```
 * Nothing else is allowed in. A change an older app would misread bumps [VERSION], and that includes a
 * new kind of ride event: a line that does not parse is damage, never skipped.
 */
internal object BackupFormat {
    const val ID = "opensab-backup"
    const val VERSION = 1

    const val MANIFEST = "manifest.json"
    const val SETTINGS = "settings.json"
    const val SENSITIVE = "sensitive.json"
    const val RIDE = "ride.json"
    const val SEGMENT = "segment.json"
    const val TRACK = "track.bin"
    const val EVENTS = "events.ndjson"

    fun ride(rideId: String, file: String) = "rides/$rideId/$file"
    fun segment(rideId: String, segmentId: String, file: String) = "rides/$rideId/$segmentId/$file"

    val json = Json {
        ignoreUnknownKeys = true
        // A default that changes in a later version must not change what this backup says.
        encodeDefaults = true
        coerceInputValues = true
    }

    /** True for the names above and nothing else: no `..`, no root, no backslash can match. */
    fun allows(name: String): Boolean {
        if (name == MANIFEST || name == SETTINGS || name == SENSITIVE) return true
        val parts = name.split('/')
        return parts[0] == "rides" && when (parts.size) {
            3 -> RideIds.isValid(parts[1]) && parts[2] == RIDE
            4 -> RideIds.isValid(parts[1]) && RideIds.isValid(parts[2]) && (parts[3] == SEGMENT || parts[3] == TRACK || parts[3] == EVENTS)
            else -> false
        }
    }
}

/** The most a backup may be, for the writer and the reader alike. */
data class BackupLimits(
    val archiveBytes: Long = 512L * 1024 * 1024,
    val unpackedBytes: Long = 1024L * 1024 * 1024,
    val entries: Int = 100_000,
    val jsonBytes: Int = 1024 * 1024,
    val eventsBytes: Int = 8 * 1024 * 1024,
    val trackBytes: Int = TrackCodec.HEADER_SIZE + RideImportRules.MAX_FIXES * TrackCodec.RECORD_SIZE,
    /** Unpacked over packed, looked at past [RATIO_FROM_BYTES]: real tracks stay under ten. */
    val ratio: Int = 100,
) {
    fun forEntry(name: String): Int = when {
        name.endsWith("/${BackupFormat.TRACK}") -> trackBytes
        name.endsWith("/${BackupFormat.EVENTS}") -> eventsBytes
        else -> jsonBytes
    }

    companion object {
        const val RATIO_FROM_BYTES = 10L * 1024 * 1024
    }
}

@Serializable
internal data class BackupManifest(
    val format: String = "",
    val version: Int = 0,
    val createdMillis: Long = 0,
    val rides: Int = 0,
    /** Totals over every ride: what tells that a line or a whole file went missing. */
    val fixes: Long = 0,
    val events: Long = 0,
)

/** What can call somebody, open something or identify a third person. Never in a log: see [toString]. */
@Serializable
data class SensitiveSettings(
    val contactName: String = "",
    val contactPhone: String = "",
    val garage: GarageSettings = GarageSettings(),
    /** Bearer tokens by action id. */
    val tokens: Map<String, String> = emptyMap(),
) {
    /** False when the restore leaves the phone's own contact: this one could not be called. */
    val hasContact: Boolean get() = CrashAlertSettings(emergencyContactPhone = contactPhone).dialablePhone() != null

    override fun toString(): String = "SensitiveSettings(<redacted>)"
}

internal object BackupSettings {

    /** What every backup carries: [settings] without the emergency contact and the garage. */
    fun withoutSensitive(settings: AppSettings): AppSettings = settings.copy(
        safety = settings.safety.copy(emergencyContactName = "", emergencyContactPhone = ""),
        garage = GarageSettings(),
        permissionsIntroSeen = false,
        restoredBy = null,
    )

    /** Its Bluetooth address follows the rider's motorcycle anywhere, and its name may be the rider's own. Each segment has the address too. */
    fun withoutMotorcycle(ride: RideDocument): RideDocument = ride.copy(vehicleAddress = null, vehicleName = null, mileage = emptyList())

    /**
     * [imported] over [current]. What the backup does not carry stays as this phone has it. Crash
     * detection that protects the rider here stays exactly as it is, whatever the backup says, and
     * it never comes back on with nobody to call.
     */
    fun merge(current: AppSettings, imported: AppSettings, sensitive: SensitiveSettings?): AppSettings {
        return imported.copy(
            safety = if (protects(current.safety)) current.safety else safety(current.safety, imported.safety, sensitive),
            garage = sensitive?.garage?.takeIf { it.actions.isNotEmpty() } ?: current.garage,
            permissionsIntroSeen = current.permissionsIntroSeen,
        )
    }

    /** On, and with somebody to call. */
    fun protects(safety: CrashAlertSettings): Boolean = safety.enabled && safety.dialablePhone() != null

    private fun safety(current: CrashAlertSettings, imported: CrashAlertSettings, sensitive: SensitiveSettings?): CrashAlertSettings {
        val contact = sensitive?.takeIf { it.hasContact }
        val safety = imported.copy(
            emergencyContactName = contact?.contactName ?: current.emergencyContactName,
            emergencyContactPhone = contact?.contactPhone ?: current.emergencyContactPhone,
        )
        return safety.copy(enabled = protects(safety))
    }

    /**
     * Puts back what [before] had wherever [current] is exactly what the restore wrote, [after].
     * Anything else the rider has changed since, and it stays. Only for settings it did write.
     */
    fun undo(current: AppSettings, before: AppSettings, after: AppSettings): AppSettings {
        val undone = undo(tree(current), tree(before), tree(after))
        return BackupFormat.json.decodeFromJsonElement(AppSettings.serializer(), undone).copy(restoredBy = null)
    }

    private fun tree(settings: AppSettings): JsonObject =
        BackupFormat.json.encodeToJsonElement(AppSettings.serializer(), settings).jsonObject

    private fun undo(current: JsonObject, before: JsonObject, after: JsonObject): JsonObject = JsonObject(
        current.mapValues { (name, value) ->
            val together = if (name in COLD_START) COLD_START else setOf(name)
            when {
                together.all { current[it] == after[it] } -> before.getValue(name)
                name in GROUPS -> undo(value.jsonObject, before.getValue(name).jsonObject, after.getValue(name).jsonObject)
                else -> value
            }
        }
    )

    /** Unrelated settings kept in one object. Crash detection and the garage are not: each goes or stays whole. */
    private val GROUPS = setOf("rides", "ai")

    /** One choice in four settings: what plays first, and in which player. */
    private val COLD_START = setOf("favoriteMediaPackage", "coldStartMediaId", "coldStartMediaLabel", "coldStartMediaPackage")
}
