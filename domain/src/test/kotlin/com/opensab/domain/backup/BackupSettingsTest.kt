package com.opensab.domain.backup

import com.opensab.domain.settings.AppSettings
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSettingsTest {

    /** Kept out of a backup unless the rider ticks the box. */
    private val sensitive = setOf(
        "quickReplies", "quickMessages",
        "coldStartMediaId", "coldStartMediaLabel", "coldStartMediaPackage",
        "safety.emergencyContactName", "safety.emergencyContactPhone",
        "garage.enabled", "garage.actions",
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
}
