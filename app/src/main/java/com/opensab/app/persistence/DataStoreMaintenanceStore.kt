package com.opensab.app.persistence

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opensab.domain.maintenance.BikeMaintenance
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
        return RidingMark(preferences[RIDING_ACTIVE] ?: return null, preferences[RIDING_AT] ?: return null)
    }

    override suspend fun setRidingMark(mark: RidingMark) {
        dataStore.edit {
            it[RIDING_ACTIVE] = mark.active
            it[RIDING_AT] = mark.atMillis
        }
    }

    private companion object {
        val RIDING_ACTIVE = booleanPreferencesKey("riding_active")
        val RIDING_AT = longPreferencesKey("riding_at")
        const val KEY_PREFIX = "maintenance_"
    }
}
