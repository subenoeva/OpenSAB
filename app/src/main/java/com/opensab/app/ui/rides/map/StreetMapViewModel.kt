package com.opensab.app.ui.rides.map

import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.domain.settings.RideMapLayer
import com.opensab.domain.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What a ride's map may fetch: whether the street map is on, and which layer the rider picked. */
data class MapChoice(val streetMap: Boolean, val layer: RideMapLayer)

/**
 * Whether this phone can draw the street map. MapLibre draws with Vulkan, which some phones, mostly old ones,
 * do not have. There it closes the app from a thread of its own, where nothing can catch it.
 */
fun interface StreetMapSupport {
    fun isAvailable(): Boolean
}

class AndroidStreetMapSupport @Inject constructor(@param:ApplicationContext private val context: Context) : StreetMapSupport {
    override fun isAvailable(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_0)

    private companion object {
        const val VULKAN_1_0 = 0x400000
    }
}

/** The rider's map settings, for the screens that draw a ride's map, and the layer picker's write. */
@HiltViewModel
class StreetMapViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    support: StreetMapSupport
) : ViewModel() {

    private val isAvailable = support.isAvailable()

    /** Starts off: a map with no streets yet is better than a request the rider turned off. */
    val choice: StateFlow<MapChoice> = settingsRepository.settingsFlow
        .map { MapChoice(it.rides.streetMap && isAvailable, it.rides.mapLayer) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MapChoice(false, RideMapLayer.STREETS))

    fun pick(layer: RideMapLayer) {
        viewModelScope.launch { settingsRepository.updateSettings { it.copy(rides = it.rides.copy(mapLayer = layer)) } }
    }
}
