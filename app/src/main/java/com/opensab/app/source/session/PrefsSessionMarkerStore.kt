package com.opensab.app.source.session

import android.content.Context
import androidx.core.content.edit
import com.opensab.app.service.SessionMarker
import com.opensab.app.service.SessionMarkerStore

/**
 * A file of its own: this is about the process, not a setting, and no backup carries it. `apply` is
 * enough, because Android waits for those writes when a service stops.
 */
class PrefsSessionMarkerStore(context: Context) : SessionMarkerStore {

    private val preferences = context.applicationContext.getSharedPreferences("session_marker", Context.MODE_PRIVATE)

    override fun read(): SessionMarker? {
        val macAddress = preferences.getString(MAC, null) ?: return null
        return SessionMarker(macAddress, preferences.getLong(AT, 0), preferences.getBoolean(CLOSED, false))
    }

    override fun write(marker: SessionMarker?) = preferences.edit {
        if (marker == null) {
            clear()
        } else {
            putString(MAC, marker.macAddress)
            putLong(AT, marker.atMillis)
            putBoolean(CLOSED, marker.closed)
        }
    }

    private companion object {
        const val MAC = "mac_address"
        const val AT = "at_millis"
        const val CLOSED = "closed"
    }
}
