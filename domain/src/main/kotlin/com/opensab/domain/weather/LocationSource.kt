package com.opensab.domain.weather

/**
 * A fix good enough for weather: coarse coordinates plus a best-effort place name.
 *
 * [locality] is null whenever reverse geocoding is unavailable or finds nothing. It is decoration
 * for the second line of the page, never a precondition.
 */
data class GeoPosition(
    val latitude: Double,
    val longitude: Double,
    val locality: String?,
    val timestampMillis: Long? = null,
) {
    override fun toString(): String = "GeoPosition(timestampMillis=$timestampMillis)"
}

/** Where the rider is: an input to the query, never a stored preference. */
interface LocationSource {

    /** null when the permission is missing, no provider is enabled, or no fix arrives in time. */
    suspend fun currentPosition(): GeoPosition?

    /**
     * Returns a position no older than [maxAgeMillis] without falling back to an expired cached
     * fix and without blocking on reverse geocoding. Returns null when no fresh fix is available.
     */
    suspend fun currentFreshPosition(maxAgeMillis: Long): GeoPosition? =
        currentPosition()?.takeIf { position ->
            val ts = position.timestampMillis ?: return@takeIf true
            val age = System.currentTimeMillis() - ts
            ts > 0L && age <= maxAgeMillis && age >= -60_000L
        }
}
