package com.opensab.domain.ride.export

import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.metrics.Stops
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideSettings
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class RideExportFormat(val extension: String, val mimeType: String) {
    GPX("gpx", "application/gpx+xml"),
    GEOJSON("geojson", "application/geo+json"),
    CSV("csv", "text/csv"),
}

/**
 * Every export goes through here, and every track through [PrivacyTrimmer] with the rider's settings.
 * What travels with the track (its start, distance, times, stops and the untitled name) is measured
 * on the trimmed track, never read from the stored summary: that one knows where the hidden part was.
 */
object RideExporter {

    const val SUMMARY_HEADER =
        "id,title,vehicle,start,end,distance_m,duration_s,moving_s,average_moving_speed_mps,max_speed_mps,elevation_gain_m,elevation_loss_m,favorite"

    fun trimmed(ride: LoadedRide, settings: RideSettings): ExportableTrack =
        PrivacyTrimmer.trim(ride.segments.filter { it.readable }.map { it.track }, settings.exportTrimMeters, settings.privateZones)

    fun write(ride: LoadedRide, format: RideExportFormat, settings: RideSettings, zone: ZoneId): String {
        val track = trimmed(ride, settings)
        val start = startOf(track)
        val name = title(ride.document, start, zone)
        return when (format) {
            RideExportFormat.GPX -> GpxWriter.write(name, start, track, track.segments.flatMap(Stops::detect))
            RideExportFormat.GEOJSON -> GeoJsonWriter.write(name, properties(ride.document, RideSummarizer.summarizePieces(track.pieces)), track)
            RideExportFormat.CSV -> CsvWriter.write(track)
        }
    }

    /** The whole log: one GPX per ride and a `rides.csv` with one summary line per ride. */
    fun writeLogZip(rides: List<LoadedRide>, settings: RideSettings, zone: ZoneId, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            val used = mutableSetOf<String>()
            for (ride in rides) {
                val base = fileName(ride, "gpx", settings, zone).removeSuffix(".gpx")
                var entry = "$base.gpx"
                var n = 2
                while (!used.add(entry)) entry = "$base (${n++}).gpx"
                zip.putNextEntry(ZipEntry(entry))
                zip.write(write(ride, RideExportFormat.GPX, settings, zone).encodeToByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("rides.csv"))
            zip.write(summaryCsv(rides, settings, zone).encodeToByteArray())
            zip.closeEntry()
        }
    }

    fun summaryCsv(rides: List<LoadedRide>, settings: RideSettings, zone: ZoneId): String = buildString {
        append(SUMMARY_HEADER).append('\n')
        for (loaded in rides) {
            val ride = loaded.document
            val track = trimmed(loaded, settings)
            val summary = RideSummarizer.summarizePieces(track.pieces)
            val cells = listOf(
                ride.id,
                CsvWriter.cell(title(ride, startOf(track), zone)),
                CsvWriter.cell(ride.vehicleName.orEmpty()),
                summary?.let { ExportFormat.time(it.startMillis) }.orEmpty(),
                summary?.let { ExportFormat.time(it.endMillis) }.orEmpty(),
                summary?.let { ExportFormat.twoDecimals(it.distanceMeters) }.orEmpty(),
                summary?.let { (it.durationMillis / 1_000).toString() }.orEmpty(),
                summary?.let { (it.movingMillis / 1_000).toString() }.orEmpty(),
                summary?.averageMovingSpeedMps?.let(ExportFormat::twoDecimals).orEmpty(),
                summary?.maxSpeedMps?.let(ExportFormat::twoDecimals).orEmpty(),
                summary?.elevation?.gainMeters?.let(ExportFormat::twoDecimals).orEmpty(),
                summary?.elevation?.lossMeters?.let(ExportFormat::twoDecimals).orEmpty(),
                ride.favorite.toString(),
            )
            append(cells.joinToString(",")).append('\n')
        }
    }

    /**
     * `yyyy-MM-dd <title>.<ext>`, or `yyyy-MM-dd HH-mm.<ext>` for an untitled ride, dated by the first
     * exported fix; nothing a file system refuses.
     */
    fun fileName(ride: LoadedRide, extension: String, settings: RideSettings, zone: ZoneId): String {
        val start = Instant.ofEpochMilli(startOf(trimmed(ride, settings))).atZone(zone)
        val day = DAY.format(start)
        val title = ride.document.title?.let(::safe)?.takeIf { it.isNotBlank() }
        return if (title != null) "$day $title.$extension" else "$day ${MINUTE.format(start)}.$extension"
    }

    private fun startOf(track: ExportableTrack): Long = track.fixes.firstOrNull()?.timeMillis ?: 0L

    /** The name a ride is exported under: its title, or its exported start in the rider's zone. */
    private fun title(ride: RideDocument, startMillis: Long, zone: ZoneId): String = ride.title?.takeIf { it.isNotBlank() }
        ?: DISPLAY.format(Instant.ofEpochMilli(startMillis).atZone(zone))

    private fun properties(ride: RideDocument, summary: RideSummary?): Map<String, Any?> {
        if (summary == null) return mapOf("vehicle" to ride.vehicleName)
        return mapOf(
            "vehicle" to ride.vehicleName,
            "distanceMeters" to summary.distanceMeters,
            "durationSeconds" to summary.durationMillis / 1_000,
            "movingSeconds" to summary.movingMillis / 1_000,
            "averageMovingSpeedMps" to summary.averageMovingSpeedMps,
            "maxSpeedMps" to summary.maxSpeedMps,
        )
    }

    private fun safe(text: String): String =
        text.map { if (it in "\\/:*?\"<>|" || it.code < 0x20) ' ' else it }.joinToString("")
            .replace(Regex(" +"), " ").trim().take(80)

    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val MINUTE = DateTimeFormatter.ofPattern("HH-mm", Locale.ROOT)
    private val DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
}
