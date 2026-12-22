package com.opensab.app.persistence

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.BootTime
import com.opensab.domain.maintenance.MaintenanceCodec
import com.opensab.domain.maintenance.MaintenanceKind
import com.opensab.domain.maintenance.RidingMark
import com.opensab.domain.ride.store.RideJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DataStoreMaintenanceStoreTest {

    /** In memory: DataStore cannot rename over its own file on a Windows JVM. */
    private class MemoryDataStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private val address = "02:00:00:00:00:01"
    private val today = LocalDate.of(2026, 3, 1)
    private val dataStore = MemoryDataStore()
    private val store = DataStoreMaintenanceStore(dataStore)
    private val key = stringPreferencesKey("maintenance_$address")

    @Test
    fun aPhoneThatNeverHadItReadsEmpty() = runTest { assertTrue(store.bikes.first().isEmpty()) }

    @Test
    fun eachBikeHasItsOwnRecord() = runTest {
        val first = BikeMaintenance.start(today, 0)
        val second = first.withReading(1_000.0, 1)
        store.update(address) { first }
        store.update("02:00:00:00:00:02") { second }
        assertEquals(mapOf(address to first, "02:00:00:00:00:02" to second), DataStoreMaintenanceStore(dataStore).bikes.first())
    }

    @Test
    fun theSignOfRidingIsKeptApartFromTheBikes() = runTest {
        assertNull(store.ridingMark())
        store.setRidingMark(RidingMark(true, BootTime("boot-3", 7)))
        assertEquals(RidingMark(true, BootTime("boot-3", 7)), DataStoreMaintenanceStore(dataStore).ridingMark())
        assertTrue(store.bikes.first().isEmpty())
    }

    @Test
    fun aRecordOfANewerVersionIsHiddenButNeverOverwritten() = runTest {
        val newer = """{"version":2,"bike":{}}"""
        dataStore.edit { it[key] = newer }
        store.update(address) { BikeMaintenance.start(today, 0) }
        assertTrue(store.bikes.first().isEmpty())
        assertEquals(newer, dataStore.data.value[key])
    }

    @Test
    fun aFirstVersionRecordAndTheRidesAlreadyOnThePhoneAreKept() = runTest {
        // Written out by hand: these are the bytes on a phone, whatever the classes become.
        val ride = RideJson.decodeRide(
            """{"id":"old","vehicleAddress":"$address","segmentIds":["s1"],"summary":{"summaryVersion":5,"startMillis":0,"endMillis":1,"distanceMeters":120000.0,"durationMillis":1,"movingMillis":1}}"""
        )
        dataStore.edit {
            it[key] = """{"version":1,"bike":{"enabled":true,"ledger":{"sinceMillis":5,"segments":{"s0":30000.0,"s1":120000.0},"alreadyCounted":{}},"readingMeters":24000000.0,"tasks":[{"kind":"CHAIN","enabled":true,"everyMeters":600000.0,"doneAtMeters":24000000.0,"announced":"OK"}]}}"""
        }
        store.update(address) { it?.reconcile(address, listOf(ride)) }

        val bike = store.bikes.first().getValue(address)
        assertEquals(24_150_000.0, bike.odometerMeters, 0.001)
        assertEquals(450_000.0, bike.status(MaintenanceKind.CHAIN, today).metersLeft!!, 0.001)
        assertEquals(bike, MaintenanceCodec.decode(MaintenanceCodec.encode(bike)))
    }
}
