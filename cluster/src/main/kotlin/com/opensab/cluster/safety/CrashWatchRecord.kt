package com.opensab.cluster.safety

import com.opensab.domain.safety.AccelerometerInfo
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.logging.Log
import java.util.Locale

/** [elapsedMillis] goes on while the processor sleeps and [awakeMillis] stops, so their difference is the sleep. */
class PhoneClock(
    val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    val awakeMillis: () -> Long = elapsedMillis,
)

/**
 * How the samples of one stretch of watching arrived: a line when it starts, another when it ends and
 * a warning at the first long gap. It says nothing about the rider, the motorcycle or the place, and
 * nothing is decided from it.
 *
 * Delays are counted from the sample that took least to arrive, because some phones do not stamp them
 * with [PhoneClock.elapsedMillis]. Not thread-safe.
 */
internal class CrashWatchRecord(private val clock: PhoneClock, private val sensor: AccelerometerInfo?) {
    private val startedAt = clock.elapsedMillis()
    private val awakeAtStart = clock.awakeMillis()
    private var samples = 0L
    private var lastSampleAt = 0L
    private var leastDelay = 0L
    private var mostDelay = 0L
    private var longestGap = 0L
    private var longGaps = 0
    private var checked: CrashSensitivity? = null

    fun started(sensitivity: CrashSensitivity, heldAwake: Boolean) {
        Log.i(
            "Crash watch started: sensor range %s, sensor memory %s, processor held awake: %s",
            sensor?.let { "%.1f g".format(Locale.ROOT, it.maxRangeG) } ?: "unknown",
            sensor?.let { "${it.memorySamples} samples (${it.reservedSamples} reserved)" } ?: "unknown",
            if (heldAwake) "yes" else "no",
        )
        checkRange(sensitivity)
    }

    /** An impact along one axis cannot be seen above the range of the sensor. */
    fun checkRange(sensitivity: CrashSensitivity) {
        if (sensitivity == checked) return
        checked = sensitivity
        val range = sensor?.maxRangeG ?: return
        if (range >= sensitivity.impactThresholdG) return
        Log.w(
            "The accelerometer measures up to %s g per axis, below the %s g of the chosen sensitivity",
            "%.1f".format(Locale.ROOT, range),
            sensitivity.impactThresholdG,
        )
    }

    fun sample(timestampMillis: Long) {
        val now = clock.elapsedMillis()
        val delay = now - timestampMillis
        if (samples++ == 0L) {
            leastDelay = delay
            mostDelay = delay
            gap(now - startedAt)
        } else {
            leastDelay = minOf(leastDelay, delay)
            mostDelay = maxOf(mostDelay, delay)
            gap(timestampMillis - lastSampleAt)
        }
        lastSampleAt = timestampMillis
    }

    fun ended(heldAwakeMillis: Long) {
        val lasted = clock.elapsedMillis() - startedAt
        gap(if (samples == 0L) lasted else clock.elapsedMillis() - leastDelay - lastSampleAt)
        Log.i(
            "Crash watch ended after %d s: %d samples, longest gap %d ms, %d gaps over %d ms, " +
                "latest arrival %d ms late, processor held awake %d s, asleep %d ms",
            lasted / 1_000,
            samples,
            longestGap,
            longGaps,
            LONG_GAP_MILLIS,
            mostDelay - leastDelay,
            heldAwakeMillis / 1_000,
            (lasted - (clock.awakeMillis() - awakeAtStart)).coerceAtLeast(0L),
        )
    }

    private fun gap(millis: Long) {
        longestGap = maxOf(longestGap, millis)
        if (millis <= LONG_GAP_MILLIS) return
        if (longGaps++ == 0) Log.w("Crash detection had no samples for %d ms: an impact there was not seen", millis)
    }

    companion object {
        /** Samples come every 20 ms. A whole impact fits in a gap like this one. */
        const val LONG_GAP_MILLIS = 1_000L
    }
}
