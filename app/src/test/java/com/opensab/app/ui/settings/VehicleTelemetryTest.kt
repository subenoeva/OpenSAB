package com.opensab.app.ui.settings

import com.opensab.app.R
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class VehicleTelemetryTest {

    private fun vehicle(
        switchType: SwitchType = SwitchType.TYPE_B,
        destinationId: DestinationId = DestinationId.EU,
        firmware: FirmwareVersion? = FirmwareVersion("01", "07"),
        cluster: ClusterDisplay = ClusterDisplay.COLOR,
    ) = KnownVehicle(
        macAddress = "02:00:00:12:34:56",
        displayName = "",
        vehicleInfo = VehicleInformation(
            vehicleType = 0,
            displayCapability = byteArrayOf(),
            switchType = switchType,
            categoryId = 0,
            seriesCode = "",
            destinationId = destinationId
        ),
        firmwareVersion = firmware,
        clusterDisplay = cluster
    )

    /** Nothing it did not report may read as if it had. */
    @Test
    fun aGenericMotorcycleOnlyShowsTheClusterItWasGiven() = assertEquals(
        VehicleTelemetry(R.string.vehicle_profile_cluster_color, firmware = null, switchType = null, market = null),
        vehicle(SwitchType.UNKNOWN, DestinationId.UNKNOWN, firmware = null).telemetry()
    )

    @Test
    fun aSegmentClusterIsShownAsSuch() = assertEquals(
        R.string.vehicle_profile_cluster_segment,
        vehicle(cluster = ClusterDisplay.SEGMENT).telemetry().clusterRes
    )

    @Test
    fun theFirmwareIsTheOneReadAndMissingWhenItWasNot() {
        assertEquals("01.07", vehicle().telemetry().firmware)
        assertNull(vehicle(firmware = null).telemetry().firmware)
    }

    @Test
    fun theSwitchgearIsNamedByItsLetter() {
        assertEquals("A", vehicle(SwitchType.TYPE_A).telemetry().switchType)
        assertEquals("B", vehicle(SwitchType.TYPE_B).telemetry().switchType)
        assertNull(vehicle(SwitchType.RESERVED).telemetry().switchType)
    }

    @Test
    fun noTwoMarketsReadTheSame() {
        val markets = (DestinationId.entries - DestinationId.UNKNOWN).map { vehicle(destinationId = it).telemetry().market }
        assertEquals(DestinationId.entries.size - 1, markets.filterNotNull().toSet().size)
    }

    /** A code the platform does not know comes back as it went in. */
    @Test
    fun everyCountryHasANameInTheLanguageOfThePhone() {
        val countries = DestinationId.entries
            .mapNotNull { vehicle(destinationId = it).telemetry().market as? VehicleMarket.Country }
        countries.forEach { assertNotEquals(it.isoCode, it.name(Locale.ENGLISH)) }

        val germany = vehicle(destinationId = DestinationId.GERMANY_TYPE2).telemetry().market as VehicleMarket.Country
        assertEquals("Alemania", germany.name(Locale.forLanguageTag("es")))
        assertEquals("Deutschland", germany.name(Locale.GERMAN))
        assertEquals(true, germany.revised)
    }
}
