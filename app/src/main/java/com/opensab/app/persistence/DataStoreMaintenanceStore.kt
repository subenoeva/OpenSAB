package com.opensab.app.persistence

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opensab.domain.maintenance.BikeMaintenance
import com.opensab.domain.maintenance.BootTime
import com.opensab.domain.maintenance.MaintenanceCodec
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.maintenance.RidingMark
import com.opensab.logging.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * [MaintenanceStore] over DataStore Preferences: one JSON entry per bike. Forgetting a bike keeps its
 * entry, so pairing it again to fix a connection does not lose its odometer.
 */
class DataStoreMaintenanceStore(private val dataStore: DataStore<Preferences>) : MaintenanceStore {

    override val bikes: Flow<Map<String, BikeMaintenance>> = dataStore.data.map { preferences ->
        preferences.asMap().entries
            .filter { it.key.name.startsWith(KEY_PREFIX) }
            .mapNotNull { (key, value) ->
                val bike = (value as? String)?.let(MaintenanceCodec::decode) ?: return@mapNotNull null
                key.name.removePrefix(KEY_PREFIX) to bike
            }
            .toMap()
    }.distinctUntilChanged()

    override suspend fun update(address: String, transform: (BikeMaintenance?) -> BikeMaintenance?) {
        val key = stringPreferencesKey(KEY_PREFIX + address)
        dataStore.edit { preferences ->
            val raw = preferences[key]
            val current = raw?.let(MaintenanceCodec::decode)
            if (raw != null && current == null) {
                Log.w("A maintenance record cannot be read by this version, leaving it untouched")
                return@edit
            }
            transform(current)?.let { preferences[key] = MaintenanceCodec.encode(it) }
        }
    }

    override suspend fun ridingMark(): RidingMark? {
        val preferences = dataStore.data.first()
        return RidingMark(
            active = preferences[RIDING_ACTIVE] ?: return null,
            at = BootTime(preferences[RIDING_BOOT] ?: return null, preferences[RIDING_ELAPSED] ?: return null),
        )
    }

    override suspend fun setRidingMark(mark: RidingMark) {
        dataStore.edit {
            it[RIDING_ACTIVE] = mark.active
            it[RIDING_BOOT] = mark.at.bootId
            it[RIDING_ELAPSED] = mark.at.elapsedMillis
        }
    }

    private companion object {
        val RIDING_ACTIVE = booleanPreferencesKey("riding_active")
        val RIDING_BOOT = stringPreferencesKey("riding_boot")
        val RIDING_ELAPSED = longPreferencesKey("riding_elapsed")
        const val KEY_PREFIX = "maintenance_"
    }
}
