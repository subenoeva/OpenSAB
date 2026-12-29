package com.opensab.domain.ride.export

import com.opensab.domain.ride.Fix
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A `FeatureCollection` with one `LineString` per piece, `[lon, lat, ele]` as GeoJSON orders them. A
 * piece of one fix is a `Point`: a line of one position is not valid.
 */
object GeoJsonWriter {

    fun write(name: String, properties: Map<String, Any?>, track: ExportableTrack): String = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") {
            track.segments.forEachIndexed { index, segment ->
                add(
                    buildJsonObject {
                        put("type", "Feature")
                        putJsonObject("geometry") {
                            val positions = segment.map(::position)
                            put("type", if (positions.size == 1) "Point" else "LineString")
                            put("coordinates", positions.singleOrNull() ?: JsonArray(positions))
                        }
                        putJsonObject("properties") {
                            put("name", name)
                            put("segment", index + 1)
                            put("startTime", ExportFormat.time(segment.first().timeMillis))
                            put("endTime", ExportFormat.time(segment.last().timeMillis))
                            for ((key, value) in properties) {
                                when (value) {
                                    null -> Unit
                                    is Number -> put(key, JsonPrimitive(value))
                                    is Boolean -> put(key, value)
                                    else -> put(key, value.toString())
                                }
                            }
                        }
                    }
                )
            }
        }
    }.toString()

    private fun position(fix: Fix): JsonArray = buildJsonArray {
        add(fix.longitude)
        add(fix.latitude)
        fix.altitudeMeters?.let { add(it) }
    }
}

/** One fix per line, SI units, an empty cell for a field the receiver did not report. */
object CsvWriter {

    const val HEADER =
        "segment,time,latitude,longitude,altitude_m,altitude_msl,speed_mps,bearing_deg,accuracy_m,vertical_accuracy_m,satellites,pressure_hpa"

    fun write(track: ExportableTrack): String = buildString {
        append(HEADER).append('\n')
        track.segments.forEachIndexed { index, segment ->
            for (fix in segment) {
                val cells = listOf(
                    (index + 1).toString(),
                    ExportFormat.time(fix.timeMillis),
                    ExportFormat.coordinate(fix.latitude),
                    ExportFormat.coordinate(fix.longitude),
                    fix.altitudeMeters?.let(ExportFormat::twoDecimals).orEmpty(),
                    fix.altitudeMeters?.let { fix.altitudeIsMsl.toString() }.orEmpty(),
                    fix.speedMps?.let(ExportFormat::twoDecimals).orEmpty(),
                    fix.bearingDegrees?.let(ExportFormat::twoDecimals).orEmpty(),
                    fix.horizontalAccuracyMeters?.let(ExportFormat::twoDecimals).orEmpty(),
                    fix.verticalAccuracyMeters?.let(ExportFormat::twoDecimals).orEmpty(),
                    fix.satellites?.toString().orEmpty(),
                    fix.pressureHpa?.let(ExportFormat::twoDecimals).orEmpty(),
                )
                append(cells.joinToString(",")).append('\n')
            }
        }
    }

    /** A CSV cell: quoted when it carries a comma, a quote or a line break. */
    /**
     * A free-text cell, quoted when it must be. One that starts like a formula (`=`, `+`, `-`, `@`, tab
     * or carriage return) gets a leading `'`, so a spreadsheet shows it instead of running it.
     */
    fun cell(text: String): String {
        val safe = if (text.firstOrNull()?.let { it in FORMULA_STARTS } == true) "'$text" else text
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    private const val FORMULA_STARTS = "=+-@\t\r"
}
