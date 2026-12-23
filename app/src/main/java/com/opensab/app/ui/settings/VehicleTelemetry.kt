package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import java.util.Locale

/**
 * The technical data of one motorcycle. Null is what it never reported: it is said as such, because
 * a plausible default would be indistinguishable from a reading.
 */
internal data class VehicleTelemetry(
    /** Declared by the rider, and the first thing to check when the projection looks degraded. */
    @param:StringRes val clusterRes: Int,
    val firmware: String?,
    /** The letter of the switchgear variant. */
    val switchType: String?,
    val market: VehicleMarket?
)

/** Where the motorcycle was built to be sold. [revised] for the second variant of the same market. */
internal sealed interface VehicleMarket {
    val revised: Boolean

    data class Country(val isoCode: String, override val revised: Boolean = false) : VehicleMarket

    /** A market that is not one country. */
    data class Region(@param:StringRes val nameRes: Int, override val revised: Boolean = false) : VehicleMarket
}

/** The name the platform gives the country, which covers every language the app has and will have. */
internal fun VehicleMarket.Country.name(locale: Locale): String =
    Locale.Builder().setRegion(isoCode).build().getDisplayCountry(locale)

internal fun KnownVehicle.telemetry() = VehicleTelemetry(
    clusterRes = clusterDisplay.labelRes(),
    // The DFU firmware. `deviceInfo` is the standard DIS profile, which nothing reads yet.
    firmware = firmwareVersion?.versionString,
    switchType = when (vehicleInfo.switchType) {
        SwitchType.TYPE_A -> "A"
        SwitchType.TYPE_B -> "B"
        SwitchType.RESERVED, SwitchType.UNKNOWN -> null
    },
    market = vehicleInfo.destinationId.market()
)

@StringRes
internal fun ClusterDisplay.labelRes(): Int = when (this) {
    ClusterDisplay.COLOR -> R.string.vehicle_profile_cluster_color
    ClusterDisplay.SEGMENT -> R.string.vehicle_profile_cluster_segment
}

private fun DestinationId.market(): VehicleMarket? = when (this) {
    DestinationId.UNKNOWN -> null
    DestinationId.DEFAULT -> VehicleMarket.Region(R.string.vehicle_market_default)
    DestinationId.EU -> VehicleMarket.Region(R.string.vehicle_market_europe)
    DestinationId.EU_TYPE2 -> VehicleMarket.Region(R.string.vehicle_market_europe, revised = true)
    DestinationId.CALIFORNIA -> VehicleMarket.Region(R.string.vehicle_market_california)
    DestinationId.LATIN_AMERICA -> VehicleMarket.Region(R.string.vehicle_market_latin_america)
    DestinationId.GULF_COUNTRIES -> VehicleMarket.Region(R.string.vehicle_market_gulf)
    DestinationId.GERMANY -> VehicleMarket.Country("DE")
    DestinationId.GERMANY_TYPE2 -> VehicleMarket.Country("DE", revised = true)
    DestinationId.FRANCE -> VehicleMarket.Country("FR")
    DestinationId.FRANCE_TYPE2 -> VehicleMarket.Country("FR", revised = true)
    DestinationId.JAPAN -> VehicleMarket.Country("JP")
    DestinationId.JAPAN_TYPE2 -> VehicleMarket.Country("JP", revised = true)
    DestinationId.AMERICA -> VehicleMarket.Country("US")
    DestinationId.AUSTRALIA -> VehicleMarket.Country("AU")
    DestinationId.BRAZIL -> VehicleMarket.Country("BR")
    DestinationId.MEXICO -> VehicleMarket.Country("MX")
    DestinationId.SOUTH_KOREA -> VehicleMarket.Country("KR")
    DestinationId.CANADA -> VehicleMarket.Country("CA")
    DestinationId.SWITZERLAND -> VehicleMarket.Country("CH")
    DestinationId.THAILAND -> VehicleMarket.Country("TH")
    DestinationId.CHINA -> VehicleMarket.Country("CN")
    DestinationId.INDONESIA -> VehicleMarket.Country("ID")
    DestinationId.INDIA -> VehicleMarket.Country("IN")
    DestinationId.VIETNAM -> VehicleMarket.Country("VN")
    DestinationId.CAMBODIA -> VehicleMarket.Country("KH")
    DestinationId.MALAYSIA -> VehicleMarket.Country("MY")
    DestinationId.MYANMAR -> VehicleMarket.Country("MM")
    DestinationId.SINGAPORE -> VehicleMarket.Country("SG")
    DestinationId.RUSSIA -> VehicleMarket.Country("RU")
    DestinationId.TAIWAN -> VehicleMarket.Country("TW")
    DestinationId.HONG_KONG -> VehicleMarket.Country("HK")
    DestinationId.PHILIPPINES -> VehicleMarket.Country("PH")
    DestinationId.LAOS -> VehicleMarket.Country("LA")
    DestinationId.TURKEY -> VehicleMarket.Country("TR")
    DestinationId.PERU -> VehicleMarket.Country("PE")
}
