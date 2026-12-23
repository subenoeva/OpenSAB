package com.opensab.domain.backup

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.ride.importer.RideImportRules
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideIds
import com.opensab.domain.ride.store.TrackCodec
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.RidingSetting
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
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
 * settings.json                                the settings declared not sensitive: see [BackupSettings]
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

/** What can call somebody, open something, identify a person or is in the rider's own words. Never in a log: see [toString]. */
@Serializable
data class SensitiveSettings(
    val contactName: String? = null,
    val contactPhone: String = "",
    /** The garage as [GarageSettings] writes it, with only the keys the backup has. */
    val garage: JsonObject = JsonObject(emptyMap()),
    /** Bearer tokens by action id. A null says there was none; an absent one says nothing. */
    val tokens: Map<String, String?> = emptyMap(),
    /** Every other sensitive setting, as [AppSettings] writes it. Only the keys the backup has. */
    val settings: JsonObject = JsonObject(emptyMap()),
) {
    /** False when the restore leaves the phone's own contact: this one could not be called. */
    val hasContact: Boolean get() = CrashAlertSettings(emergencyContactPhone = contactPhone).dialablePhone() != null

    /** The address of each action by id, null when the backup does not say it. */
    internal val garageUrls: Map<String, String?>
        get() = (garage["actions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .mapNotNull { action -> action.text("id")?.let { it to action.text("url") } }.toMap()

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    override fun toString(): String = "SensitiveSettings(<redacted>)"
}

/**
 * Which settings go in a backup, and where. A setting is sensitive unless it is declared otherwise
 * here, by its path in the JSON: what the rider wrote, or what tells who the rider is, never is.
 */
internal object BackupSettings {

    val PUBLIC = setOf(
        "autoConnect", "autoDisconnect", "keepScreenOnWhileRiding", "showOnLockScreen", "themeMode",
        "rootMenuOrder", "rootMenuHidden",
        "favoriteMediaPackage", "autoResumeMusicOnConnect", "autoPauseMusicOnDisconnect", "handlebarVolumeControl",
        "muteAction", "holdDownAction", "musicAutoReturnSeconds",
        "interceptGpsNotifications", "temperatureUnit", "inboundCallMode", "inboundMessageMode",
        "soundCuesEnabled", "voiceVerbosityChoice", "quickMessagesEnabled",
        "replySentLingerSeconds", "weatherRefreshMinutes", "sabModeWaitSeconds", "ctsClockSync",
        "verboseLoggingChoice", "sessionLogLimitMb", "sessionJournalEnabled", "sabModeRerequestOnHuMode", "projectWithoutSabModeGrant",
        "rides.enabled", "rides.gnssMode", "rides.mergeWindowMinutes", "rides.retention", "rides.exportTrimMeters",
        // Personal, but no more than the rides themselves, which go in whole. The screen says so.
        "rides.privateZones",
        "rides.distanceUnit", "rides.notifyOnSave", "rides.streetMap", "rides.mapLayer",
        "ai.enabled", "ai.summarizeLongMessages", "ai.contextualQuickReplies", "ai.rideSummaries",
        "safety.enabled", "safety.countdownSeconds", "safety.sensitivity",
        "autoCheckUpdates",
        // The last one goes with the profile: it says what whoever accepted it was shown.
        "ridingProfile", "autoOpenRiding", "manualRidingSettings", "autoOpenOffered",
    )

    /** Of this phone, and in no backup. */
    val LOCAL = setOf("permissionsIntroSeen", "restoredBy", "ridingProfileAsked")

    /** Sensitive, with a place of their own in [SensitiveSettings]. */
    private val APART = setOf("safety.emergencyContactName", "safety.emergencyContactPhone", "garage.enabled", "garage.actions", "garage.inRootMenu")

    fun public(settings: AppSettings): JsonObject = public(tree(settings))

    fun public(settings: JsonObject): JsonObject = settings.only { it in PUBLIC }

    fun sensitive(settings: AppSettings): JsonObject = sensitive(tree(settings))

    fun sensitive(settings: JsonObject): JsonObject = settings.only { it !in PUBLIC && it !in LOCAL && it !in APART }

    private fun JsonObject.only(under: String = "", wanted: (String) -> Boolean): JsonObject = JsonObject(
        buildMap {
            for ((name, value) in this@only) {
                if (value is JsonObject) value.only("$under$name.", wanted).takeIf { it.isNotEmpty() }?.let { put(name, it) }
                else if (wanted(under + name)) put(name, value)
            }
        }
    )

    /** Its Bluetooth address follows the rider's motorcycle anywhere, and its name may be the rider's own. */
    fun withoutMotorcycle(ride: RideDocument): RideDocument = ride.copy(vehicleAddress = null, vehicleName = null)

    /** [omitted] elements of the backup are not here and could not be made. */
    class Merged(val settings: AppSettings, val omitted: Int)

    /**
     * [imported] over [current], field by field: what the backup does not carry, or this version
     * cannot read, stays as this phone has it. Crash detection that protects the rider here stays
     * exactly as it is, whatever the backup says, and it never comes back on with nobody to call.
     */
    fun merge(current: AppSettings, imported: JsonObject, sensitive: SensitiveSettings?): Merged {
        val overlay = Overlay()
        var merged = overlay.over(tree(current), public(imported))
        if (sensitive != null) {
            merged = overlay.over(merged, sensitive(sensitive.settings))
            merged = overlay.over(merged, JsonObject(mapOf("garage" to sensitive.garage)))
        }
        val settings = BackupFormat.json.decodeFromJsonElement(AppSettings.serializer(), merged)
        val saysSafety = (imported["safety"] as? JsonObject)?.containsKey("enabled") == true
        // A backup from before profiles does not say who chose its values, so they are the rider's.
        val unsaid = if ("manualRidingSettings" in imported) emptyList() else RidingSetting.entries.map { it.key }.filter { it in imported }
        return Merged(
            settings.copy(
                safety = if (protects(current.safety)) current.safety else safety(settings.safety, sensitive, saysSafety),
                // With no action to bring, the ones here stay. Its switches come all the same.
                garage = if (fromBackup(settings, sensitive).isEmpty()) settings.garage.copy(actions = current.garage.actions) else settings.garage,
                manualRidingSettings = settings.manualRidingSettings + unsaid,
                ridingProfileAsked = current.ridingProfileAsked,
                permissionsIntroSeen = current.permissionsIntroSeen,
                restoredBy = current.restoredBy,
            ),
            overlay.omitted,
        )
    }

    /** The garage actions in [merged] that the backup has too. */
    fun fromBackup(merged: AppSettings, sensitive: SensitiveSettings?): List<GarageAction> {
        val ids = sensitive?.garageUrls.orEmpty().keys
        return merged.garage.actions.filter { it.id in ids }
    }

    /**
     * What an element that is not on this phone can do without. Any other field it lacks leaves it
     * out: the default of the app is not what the rider had.
     */
    private val MAY_BE_ABSENT = setOf("garage.actions.body", "garage.actions.geofence")

    /**
     * The one place where a backup is laid over what is here, the same at any depth. A field that is
     * absent, or that its type does not take, stays as it is here; a null erases where the type
     * allows it. Elements with an id are matched by it, and one that is not here is made only whole.
     */
    private class Overlay {
        var omitted = 0
            private set

        fun over(here: JsonObject, from: JsonObject): JsonObject = merge("", AppSettings.serializer().descriptor, here, from) as JsonObject

        /** Null when there is nothing [here] and [from] is not enough. */
        private fun merge(path: String, type: SerialDescriptor, here: JsonElement?, from: JsonElement): JsonElement? = when {
            from is JsonNull -> if (type.isNullable) from else here
            type.kind == StructureKind.CLASS -> fields(path, type, here, from)
            type.kind == StructureKind.LIST -> list(path, type.getElementDescriptor(0), here, from)
            fits(type, from) -> from
            else -> here
        }

        private fun fields(path: String, type: SerialDescriptor, here: JsonElement?, from: JsonElement): JsonElement? {
            if (from !is JsonObject) return here
            val own = here as? JsonObject
            val fields = mutableMapOf<String, JsonElement>()
            for (n in 0 until type.elementsCount) {
                val name = type.getElementName(n)
                val at = if (path.isEmpty()) name else "$path.$name"
                val mine = own?.get(name)
                val theirs = from[name]
                val value = if (theirs == null) mine else merge(at, type.getElementDescriptor(n), mine, theirs)
                if (value != null) fields[name] = value
                else if (theirs != null || at !in MAY_BE_ABSENT) return here
            }
            return JsonObject(fields)
        }

        private fun list(path: String, item: SerialDescriptor, here: JsonElement?, from: JsonElement): JsonElement? {
            if (from !is JsonArray) return here
            if (item.kind != StructureKind.CLASS || "id" !in item.elementNames) {
                // Nothing tells its elements apart, so it comes whole or not at all.
                return JsonArray(from.map { merge(path, item, null, it) ?: return here })
            }
            val mine = (here as? JsonArray).orEmpty().associateBy { (it as JsonObject)["id"] }
            val elements = from.mapNotNull { merge(path, item, mine[(it as? JsonObject)?.get("id")], it) }
            omitted += from.size - elements.size
            return if (elements.isEmpty() && from.isNotEmpty()) here else JsonArray(elements)
        }

        private fun fits(type: SerialDescriptor, value: JsonElement): Boolean {
            if (value !is JsonPrimitive) return false
            return when (type.kind) {
                PrimitiveKind.STRING -> value.isString
                SerialKind.ENUM -> value.isString && value.content in type.elementNames
                PrimitiveKind.BOOLEAN -> !value.isString && value.booleanOrNull != null
                PrimitiveKind.INT -> !value.isString && value.intOrNull != null
                PrimitiveKind.LONG -> !value.isString && value.longOrNull != null
                PrimitiveKind.DOUBLE -> !value.isString && value.doubleOrNull?.isFinite() == true
                else -> false
            }
        }
    }

    /** On, and with somebody to call. */
    fun protects(safety: CrashAlertSettings): Boolean = safety.enabled && safety.dialablePhone() != null

    /** [merged] has this phone's contact. [said] is false when the backup does not say whether it was on. */
    private fun safety(merged: CrashAlertSettings, sensitive: SensitiveSettings?, said: Boolean): CrashAlertSettings {
        val contact = sensitive?.takeIf { it.hasContact }
        val safety = if (contact == null) merged else merged.copy(
            // The name here is of the number here: it is not put on another one.
            emergencyContactName = contact.contactName ?: merged.emergencyContactName.takeIf { contact.contactPhone == merged.emergencyContactPhone }.orEmpty(),
            emergencyContactPhone = contact.contactPhone,
        )
        return if (said) safety.copy(enabled = protects(safety)) else safety
    }

    /**
     * Puts back what [before] had wherever [current] is exactly what the restore wrote, [after].
     * Anything else the rider has changed since, and it stays. Only for settings it did write.
     * [garage] is for the caller to say, as its tokens are kept elsewhere.
     */
    fun undo(current: AppSettings, before: AppSettings, after: AppSettings, garage: Boolean): AppSettings {
        val undone = undo(tree(current), tree(before), tree(after))
        return BackupFormat.json.decodeFromJsonElement(AppSettings.serializer(), undone)
            .copy(garage = if (garage) before.garage else current.garage, restoredBy = null)
            // What stays is what the rider changed since.
            .let { RidingProfilePolicy.edited(before, it) }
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
