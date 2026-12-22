package com.opensab.domain.maintenance

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where each bike's maintenance is kept, by its address. A bike never set up has no entry. */
interface MaintenanceStore {
    val bikes: Flow<Map<String, BikeMaintenance>>

    /**
     * Atomically replaces the record of [address]; null in means there is none, null out changes
     * nothing. [transform] can run more than once. A record this version cannot read is left as is.
     */
    suspend fun update(address: String, transform: (BikeMaintenance?) -> BikeMaintenance?)

    /** Null until riding has been watched for the first time. */
    suspend fun ridingMark(): RidingMark?

    suspend fun setRidingMark(mark: RidingMark)
}

object MaintenanceCodec {

    const val VERSION = 1

    @Serializable
    private data class Envelope(val version: Int = VERSION, val bike: BikeMaintenance)

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun encode(bike: BikeMaintenance): String = json.encodeToString(Envelope.serializer(), Envelope(bike = bike))

    /** Null for a broken record or one a newer version wrote. */
    fun decode(text: String): BikeMaintenance? = try {
        json.decodeFromString(Envelope.serializer(), text).takeIf { it.version <= VERSION }?.bike
    } catch (_: IllegalArgumentException) {
        null
    }
}
