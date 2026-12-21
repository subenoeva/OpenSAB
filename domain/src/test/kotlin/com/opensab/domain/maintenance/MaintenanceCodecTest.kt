package com.opensab.domain.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class MaintenanceCodecTest {

    private val bike = BikeMaintenance.start("AA", emptyList(), LocalDate.of(2026, 3, 1)).withReading(24_000_000.0)

    @Test
    fun aRecordSurvivesTheRoundTrip() = assertEquals(bike, MaintenanceCodec.decode(MaintenanceCodec.encode(bike)))

    @Test
    fun missingFieldsTakeTheirDefaultsAndUnknownOnesAreIgnored() {
        val text = """{"version":1,"future":true,"bike":{"enabled":true,"tasks":[{"kind":"CHAIN","colour":"red"}]}}"""
        assertEquals(BikeMaintenance(enabled = true, tasks = listOf(MaintenanceTask(MaintenanceKind.CHAIN))), MaintenanceCodec.decode(text))
    }

    @Test
    fun brokenAndNewerRecordsAreNotRead() {
        assertNull(MaintenanceCodec.decode("{"))
        assertNull(MaintenanceCodec.decode("""{"version":2,"bike":{}}"""))
        assertNull(MaintenanceCodec.decode("""{"version":1,"bike":{"tasks":[{"kind":"FORK_OIL"}]}}"""))
    }
}
