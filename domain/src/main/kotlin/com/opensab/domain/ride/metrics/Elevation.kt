package com.opensab.domain.ride.metrics

import com.opensab.domain.ride.Fix
import kotlinx.serialization.Serializable
import kotlin.math.pow

enum class AltitudeSource { BAROMETER, GNSS, NONE }

@Serializable
data class GainLoss(val gainMeters: Double, val lossMeters: Double)

@Serializable
data class ElevationStats(
    val source: AltitudeSource,
    val gainMeters: Double? = null,
    val lossMeters: Double? = null,
    val minMeters: Double? = null,
    val maxMeters: Double? = null,
)

object Elevation {

    const val BAROMETER_THRESHOLD_METERS = 2.0
    const val GNSS_THRESHOLD_METERS = 5.0
    const val BAROMETER_SHARE = 0.8
    const val ANCHOR_WINDOW_MILLIS = 60_000L
    const val ANCHOR_MAX_VERTICAL_ACCURACY_METERS = 10.0
    const val SPIKE_HALF_WINDOW_MILLIS = 2_000L
    /** Pressure at speed swings by metres for seconds: twenty seconds of context settle it. */
    const val SMOOTHING_HALF_WINDOW_MILLIS = 10_000L
    private const val SEA_LEVEL_HPA = 1_013.25

    /**
     * Barometer when at least four fixes in five carry a pressure, GNSS otherwise, smoothed by time
     * (a short median for spikes, then a mean for swings), then counted with hysteresis.
     */
    fun of(fixes: List<Fix>): ElevationStats = of(listOf(TrackPiece(fixes, GapBefore.NONE)))

    /** The same source and anchor for the whole ride; smoothing and counting start over after each pause. */
    @JvmName("ofPieces")
    fun of(pieces: List<TrackPiece>): ElevationStats {
        val (source, runs) = smoothed(pieces)
        if (source == AltitudeSource.NONE) return ElevationStats(AltitudeSource.NONE)
        val threshold = if (source == AltitudeSource.BAROMETER) BAROMETER_THRESHOLD_METERS else GNSS_THRESHOLD_METERS
        val altitudes = runs.map { run -> run.map { it.second } }
        val counted = altitudes.map { accumulate(it, threshold) }
        val all = altitudes.flatten()
        return ElevationStats(source, counted.sumOf { it.gainMeters }, counted.sumOf { it.lossMeters }, all.min(), all.max())
    }

    /** One anchor; a rise or a drop of at least [threshold] from it counts and moves the anchor. */
    fun accumulate(series: List<Double>, threshold: Double): GainLoss {
        if (series.isEmpty()) return GainLoss(0.0, 0.0)
        var anchor = series.first()
        var gain = 0.0
        var loss = 0.0
        for (altitude in series.drop(1)) {
            if (altitude - anchor >= threshold) {
                gain += altitude - anchor
                anchor = altitude
            } else if (anchor - altitude >= threshold) {
                loss += anchor - altitude
                anchor = altitude
            }
        }
        return GainLoss(gain, loss)
    }

    /** The smoothed altitude the climb is counted on, with the time of each sample: what a chart should draw. */
    fun series(fixes: List<Fix>): Pair<AltitudeSource, List<Pair<Long, Double>>> = series(listOf(TrackPiece(fixes, GapBefore.NONE)))

    @JvmName("seriesOfPieces")
    fun series(pieces: List<TrackPiece>): Pair<AltitudeSource, List<Pair<Long, Double>>> =
        smoothed(pieces).let { (source, runs) -> source to runs.flatten() }

    /** One list for each stretch between pauses, none of them empty. */
    private fun smoothed(pieces: List<TrackPiece>): Pair<AltitudeSource, List<List<Pair<Long, Double>>>> {
        val fixes = pieces.flatMap { it.fixes }
        val withPressure = fixes.filter { it.pressureHpa != null }
        val (source, altitudeOf) = when {
            fixes.isNotEmpty() && withPressure.size >= BAROMETER_SHARE * fixes.size ->
                AltitudeSource.BAROMETER to barometricAltitudes(withPressure)
            fixes.any { it.altitudeMeters != null } -> {
                // One reference only: sea level when the receiver gives it, else the ellipsoid. Mixing
                // them steps by the geoid height (~50 m in Spain) every time the receiver flips.
                val msl = fixes.any { it.altitudeMeters != null && it.altitudeIsMsl }
                AltitudeSource.GNSS to { fix: Fix -> fix.altitudeMeters.takeIf { fix.altitudeIsMsl == msl } }
            }
            else -> return AltitudeSource.NONE to emptyList()
        }
        val runs = TrackPieces.betweenPauses(pieces).map { run ->
            val samples = run.flatMap { it.fixes }.mapNotNull { fix -> altitudeOf(fix)?.let { fix.timeMillis to it } }
            val times = samples.map { it.first }
            times.zip(meanOverTime(times, medianOverTime(times, samples.map { it.second })))
        }
        return source to runs.filter { it.isNotEmpty() }
    }

    /** Centred median over [halfWindowMillis] each side, by time: a lone spike goes. */
    fun medianOverTime(times: List<Long>, series: List<Double>, halfWindowMillis: Long = SPIKE_HALF_WINDOW_MILLIS): List<Double> =
        windows(times, halfWindowMillis).map { (from, to) -> series.subList(from, to + 1).sorted().let { it[it.size / 2] } }

    /** Centred mean over [halfWindowMillis] each side, by time: a swing back and forth averages out. */
    fun meanOverTime(times: List<Long>, series: List<Double>, halfWindowMillis: Long = SMOOTHING_HALF_WINDOW_MILLIS): List<Double> =
        windows(times, halfWindowMillis).map { (from, to) -> series.subList(from, to + 1).average() }

    /** For each sample, the first and last index within [halfWindowMillis] of it; the edges use what they have. */
    private fun windows(times: List<Long>, halfWindowMillis: Long): List<Pair<Int, Int>> {
        var from = 0
        var to = 0
        return times.indices.map { i ->
            while (times[i] - times[from] > halfWindowMillis) from++
            if (to < i) to = i
            while (to + 1 < times.size && times[to + 1] - times[i] <= halfWindowMillis) to++
            from to to
        }
    }

    fun barometricAltitude(pressureHpa: Double): Double =
        44_330.0 * (1.0 - (pressureHpa / SEA_LEVEL_HPA).pow(1.0 / 5.255))

    /**
     * Relative altitude from pressure, shifted so that its median over the first minute matches the
     * median sea-level altitude the receiver gave there with a good vertical accuracy. Without such
     * fixes it stays relative to standard pressure.
     */
    private fun barometricAltitudes(fixes: List<Fix>): (Fix) -> Double? {
        val start = fixes.first().timeMillis
        val anchors = fixes.filter {
            it.timeMillis - start <= ANCHOR_WINDOW_MILLIS && it.altitudeIsMsl && it.altitudeMeters != null &&
                (it.verticalAccuracyMeters ?: Double.MAX_VALUE) <= ANCHOR_MAX_VERTICAL_ACCURACY_METERS
        }
        val offset = if (anchors.isEmpty()) {
            0.0
        } else {
            median(anchors.map { it.altitudeMeters!! }) - median(anchors.map { barometricAltitude(it.pressureHpa!!) })
        }
        return { fix -> fix.pressureHpa?.let { barometricAltitude(it) + offset } }
    }

    private fun median(values: List<Double>): Double = values.sorted()[values.size / 2]
}
