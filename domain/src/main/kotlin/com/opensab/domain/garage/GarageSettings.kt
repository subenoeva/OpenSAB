package com.opensab.domain.garage

import kotlinx.serialization.Serializable

/** HTTP verb used when triggering a [GarageAction] webhook. */
@Serializable
enum class GarageHttpMethod {
    GET,
    POST,
}

/** Optional proximity zone that surfaces a one-tap prompt on the motorcycle cluster. */
@Serializable
data class GarageGeofence(
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Int = DEFAULT_RADIUS_METERS,
) {
    override fun toString(): String = "GarageGeofence(radiusMeters=$radiusMeters)"

    companion object {
        const val MIN_RADIUS_METERS = 30
        const val MAX_RADIUS_METERS = 2_000
        const val DEFAULT_RADIUS_METERS = 150
    }
}

/**
 * One rider-configured webhook action (garage door, gate, Home Assistant scene).
 *
 * Authentication tokens are intentionally excluded from this serializable model and stored in
 * [GarageSecretStore] instead so secrets never live in plain preferences JSON.
 */
@Serializable
data class GarageAction(
    val id: String,
    val name: String,
    val url: String,
    val method: GarageHttpMethod = GarageHttpMethod.POST,
    val body: String? = null,
    val geofence: GarageGeofence? = null,
) {
    override fun toString(): String = "GarageAction(id=$id, method=$method, geofence=$geofence)"
}

/** Persistent user settings for garage / IoT webhook quick actions. */
@Serializable
data class GarageSettings(
    val enabled: Boolean = false,
    val actions: List<GarageAction> = emptyList(),

    /**
     * Whether the cluster's root carousel offers the actions on demand. Its own switch: [enabled]
     * governs only the proximity prompts, and either works without the other.
     */
    val inRootMenu: Boolean = false,
)
