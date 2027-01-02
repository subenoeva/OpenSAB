package com.opensab.domain.backup

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.domain.settings.SabModeWelcome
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
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSettingsTest {

    /** Kept out of a backup unless the rider ticks the box. */
    private val sensitive = setOf(
        "quickReplies", "quickMessages",
        "coldStartMediaId", "coldStartMediaLabel", "coldStartMediaPackage",
        "safety.emergencyContactName", "safety.emergencyContactPhone",
        "garage.enabled", "garage.actions", "garage.inRootMenu",
    )

    /** What lists hold goes where the list goes. */
    private val inLists = setOf(
        "rides.privateZones[].latitude", "rides.privateZones[].longitude", "rides.privateZones[].radiusMeters",
        "garage.actions[].id", "garage.actions[].name", "garage.actions[].url", "garage.actions[].method", "garage.actions[].body",
        "garage.actions[].geofence.latitude", "garage.actions[].geofence.longitude", "garage.actions[].geofence.radiusMeters",
    )

    private fun keys(of: SerialDescriptor, under: String): Set<String> = (0 until of.elementsCount).flatMapTo(mutableSetOf()) { n ->
        val path = under + of.getElementName(n)
        val element = of.getElementDescriptor(n)
        when (element.kind) {
            StructureKind.CLASS -> keys(element, "$path.")
            StructureKind.LIST -> {
                val item = element.getElementDescriptor(0)
                setOf(path) + if (item.kind == StructureKind.CLASS) keys(item, "$path[].") else emptySet()
            }
            else -> setOf(path)
        }
    }

    /**
     * Failing here? A setting is new or renamed. If it holds the rider's own words or tells anything
     * of a person or a place, add it to [sensitive]; if it does not, to [BackupSettings.PUBLIC]; if it
     * only makes sense on this phone, to [BackupSettings.LOCAL]. Until then it is taken as sensitive.
     */
    @Test
    fun everySettingIsDeclaredSensitiveOrNot() {
        assertEquals((BackupSettings.PUBLIC + BackupSettings.LOCAL + sensitive + inLists).sorted(), keys(AppSettings.serializer().descriptor, "").sorted())
        assertEquals(emptySet<String>(), BackupSettings.PUBLIC intersect (BackupSettings.LOCAL + sensitive))
    }

    @Test
    fun aSettingNobodyDeclaredIsSensitive() {
        val settings = Json.parseToJsonElement("""{"brandNew":"x","autoConnect":true,"restoredBy":"y","rides":{"enabled":true,"brandNew":[1]}}""").jsonObject
        assertEquals("""{"autoConnect":true,"rides":{"enabled":true}}""", BackupSettings.public(settings).toString())
        assertEquals("""{"brandNew":"x","rides":{"brandNew":[1]}}""", BackupSettings.sensitive(settings).toString())
    }

    /** Every kind of value there is gets across, or the overlay would silently keep the one here. */
    @Test
    fun everySettingThatCanBeReadComesFromTheBackup() {
        val json = Json { encodeDefaults = true }
        val here = json.encodeToJsonElement(AppSettings.serializer(), AppSettings()).jsonObject
        fun other(type: SerialDescriptor, value: JsonElement): JsonElement = when (type.kind) {
            StructureKind.CLASS -> JsonObject((0 until type.elementsCount).associate { n ->
                type.getElementName(n) to other(type.getElementDescriptor(n), (value as? JsonObject)?.get(type.getElementName(n)) ?: JsonNull)
            })
            StructureKind.LIST -> JsonArray(listOf(other(type.getElementDescriptor(0), JsonNull)))
            SerialKind.ENUM -> JsonPrimitive(type.elementNames.last { JsonPrimitive(it) != value })
            PrimitiveKind.STRING -> JsonPrimitive("x")
            PrimitiveKind.BOOLEAN -> JsonPrimitive((value as? JsonPrimitive)?.booleanOrNull != true)
            PrimitiveKind.INT -> JsonPrimitive(7)
            PrimitiveKind.DOUBLE -> JsonPrimitive(1.5)
            else -> throw AssertionError("a kind the overlay does not read: ${type.kind}")
        }
        val there = other(AppSettings.serializer().descriptor, here).jsonObject
        val sensitive = SensitiveSettings("x", "112", there.getValue("garage").jsonObject, settings = BackupSettings.sensitive(there))
        val merged = BackupSettings.merge(AppSettings(), BackupSettings.public(there), sensitive)
        val expected = json.decodeFromJsonElement(AppSettings.serializer(), there).let {
            it.copy(safety = it.safety.copy(emergencyContactPhone = "112"), setupSeen = false, setupPage = null, restoredBy = null)
        }
        assertEquals(expected, merged.settings)
        assertEquals(0, merged.omitted)
    }

    private fun restored(here: AppSettings, backup: String) =
        BackupSettings.merge(here, Json.parseToJsonElement(backup).jsonObject, sensitive = null)

    @Test
    fun theChosenWelcomeTravelsInTheBackup() {
        val there = Json { encodeDefaults = true }
            .encodeToJsonElement(AppSettings.serializer(), AppSettings(sabModeWelcome = SabModeWelcome.OFF)).jsonObject

        val merged = BackupSettings.merge(AppSettings(), BackupSettings.public(there), sensitive = null)

        assertEquals(SabModeWelcome.OFF, merged.settings.sabModeWelcome)
    }

    @Test
    fun theChosenNavigationStripTravelsInTheBackup() {
        val there = Json { encodeDefaults = true }
            .encodeToJsonElement(AppSettings.serializer(), AppSettings(navigationStripMode = NavigationStripMode.WHEN_NEEDED))
            .jsonObject

        val merged = BackupSettings.merge(AppSettings(), BackupSettings.public(there), sensitive = null)

        assertEquals(NavigationStripMode.WHEN_NEEDED, merged.settings.navigationStripMode)
    }

    @Test
    fun theIdleStripsTravelInTheBackup() {
        val chosen = AppSettings(messagePreviewMode = MessagePreviewMode.SENDER, nowPlayingStrip = true, rideSummaryStrip = true)
        fun AppSettings.strips() = Triple(messagePreviewMode, nowPlayingStrip, rideSummaryStrip)

        val there = Json { encodeDefaults = true }.encodeToJsonElement(AppSettings.serializer(), chosen).jsonObject
        val merged = BackupSettings.merge(AppSettings(), BackupSettings.public(there), sensitive = null)
        assertEquals(chosen.strips(), merged.settings.strips())

        for (backup in listOf("""{"autoConnect":false}""", """{"messagePreviewMode":"ALL","autoConnect":false}""")) {
            val kept = restored(chosen, backup).settings
            assertEquals(backup, chosen.strips(), kept.strips())
            assertEquals(backup, false, kept.autoConnect)
        }
    }

    @Test
    fun aBackupFromBeforeTheWelcomeLeavesTheDefault() {
        val merged = restored(AppSettings(), """{"autoConnect":false}""")

        assertEquals(SabModeWelcome.ON_TIMEOUT, merged.settings.sabModeWelcome)
        assertEquals(false, merged.settings.autoConnect)
    }

    @Test
    fun aWelcomeThisVersionDoesNotKnowKeepsTheOneHere() {
        val here = AppSettings(sabModeWelcome = SabModeWelcome.BEFORE_REQUEST)

        val merged = restored(here, """{"sabModeWelcome":"LATER","autoConnect":false}""")

        assertEquals(SabModeWelcome.BEFORE_REQUEST, merged.settings.sabModeWelcome)
        assertEquals(false, merged.settings.autoConnect)
    }
}
