package com.opensab.domain.ride.export

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.metrics.RecordedTrack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class TabularWritersTest {

    private val g7 = Fix(
        timeMillis = 1_781_429_400_000L,
        latitude = 42.5,
        longitude = -8.8,
        altitudeMeters = 12.34,
        altitudeIsMsl = true,
        speedMps = 13.89,
        bearingDegrees = 90.5,
        horizontalAccuracyMeters = 4.2,
        satellites = 9,
        pressureHpa = 1013.2,
    )
    private val bare = Fix(timeMillis = g7.timeMillis + 60_000, latitude = 42.5, longitude = -8.79)
    private val track = PrivacyTrimmer.trim(listOf(RecordedTrack(listOf(g7, bare))), 0, emptyList())

    @Test
    fun geoJsonPutsLongitudeFirstAndLeavesOutAMissingAltitude() {
        val root = Json.parseToJsonElement(GeoJsonWriter.write("Ride", mapOf("distanceMeters" to 1234.5), track)).jsonObject
        val feature = (root["features"] as JsonArray).single().jsonObject
        val coordinates = feature["geometry"]!!.jsonObject["coordinates"]!!.jsonArray

        assertEquals("FeatureCollection", root["type"]!!.jsonPrimitive.content)
        assertEquals("LineString", feature["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(listOf(-8.8, 42.5, 12.34), coordinates[0].jsonArray.map { it.jsonPrimitive.double })
        assertEquals(listOf(-8.79, 42.5), coordinates[1].jsonArray.map { it.jsonPrimitive.double })
        assertEquals(1234.5, (feature["properties"] as JsonObject)["distanceMeters"]!!.jsonPrimitive.double, 0.0)
        assertEquals("Ride", feature["properties"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    /** One segment paused so that it is left in pieces of these [sizes]. */
    private fun pieces(vararg sizes: Int): ExportableTrack {
        val fixes = (0 until sizes.sum()).map { bare.copy(timeMillis = g7.timeMillis + it * 1_000, longitude = -8.8 + it * 0.001) }
        val pauses = sizes.runningFold(0, Int::plus).drop(1).dropLast(1)
        return PrivacyTrimmer.trim(
            listOf(RecordedTrack(fixes, pauses.map { RideEvent.Marker(g7.timeMillis, null, null, MarkerKind.RIDER_PAUSED, fixIndex = it) })),
            0,
            emptyList(),
        )
    }

    private data class Geometry(val type: String, val segment: Int, val coordinates: JsonArray)

    private fun geometries(track: ExportableTrack) =
        Json.parseToJsonElement(GeoJsonWriter.write("Ride", emptyMap(), track)).jsonObject["features"]!!.jsonArray.map { it.jsonObject }.map {
            val geometry = it["geometry"]!!.jsonObject
            Geometry(geometry["type"]!!.jsonPrimitive.content, it["properties"]!!.jsonObject["segment"]!!.jsonPrimitive.int, geometry["coordinates"]!!.jsonArray)
        }

    @Test
    fun aPieceOfOneFixIsAPoint() {
        val written = geometries(pieces(2, 1))

        assertEquals(listOf("LineString", "Point"), written.map { it.type })
        assertEquals(listOf(1, 2), written.map { it.segment })
        assertEquals("a position, not a list of them", listOf(-8.798, 42.5), written[1].coordinates.map { it.jsonPrimitive.double })
    }

    @Test
    fun noLineHasLessThanTwoPositions() {
        for (geometry in geometries(pieces(1, 3, 1, 2, 1))) {
            assertEquals(geometry.type == "LineString", geometry.coordinates.size >= 2 && geometry.coordinates.first() is JsonArray)
        }
    }

    @Test
    fun csvCountsAPauseAsAnotherSegment() {
        assertEquals(listOf("1", "1", "2"), CsvWriter.write(pieces(2, 1)).trimEnd().lines().drop(1).map { it.substringBefore(',') })
    }

    @Test
    fun csvHasAHeaderAndEmptyCellsForMissingFields() {
        val lines = CsvWriter.write(track).lines()

        assertEquals(
            "segment,time,latitude,longitude,altitude_m,altitude_msl,speed_mps,bearing_deg,accuracy_m,vertical_accuracy_m,satellites,pressure_hpa",
            lines[0]
        )
        assertEquals("1,2026-06-14T09:30:00.000Z,42.5000000,-8.8000000,12.34,true,13.89,90.50,4.20,,9,1013.20", lines[1])
        assertEquals("1,2026-06-14T09:31:00.000Z,42.5000000,-8.7900000,,,,,,,,", lines[2])
    }

    /** A spreadsheet runs a cell that starts like a formula: a ride titled "=HYPERLINK(...)" must stay text. */
    @Test
    fun aCellThatStartsLikeAFormulaIsKeptAsText() {
        assertEquals("'=HYPERLINK(\"x\")".let { "\"" + it.replace("\"", "\"\"") + "\"" }, CsvWriter.cell("=HYPERLINK(\"x\")"))
        assertEquals("'+34 600", CsvWriter.cell("+34 600"))
        assertEquals("'@home", CsvWriter.cell("@home"))
        assertEquals("'-1", CsvWriter.cell("-1"))
        assertEquals("Costa", CsvWriter.cell("Costa"))
    }
}
