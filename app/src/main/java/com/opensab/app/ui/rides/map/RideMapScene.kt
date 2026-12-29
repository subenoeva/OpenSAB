package com.opensab.app.ui.rides.map

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.MotionDetector
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.metrics.Lean
import com.opensab.domain.ride.metrics.Stop
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideDocument
import kotlin.math.abs

/** Which map draws the scene: the own trace, an imported offline map, or the rider's online tiles. */
enum class RideColoring { SPEED, ALTITUDE, LEAN }

/** One piece of the route, recorded without interruption: its points, its colour ramp per point (0 to 1), and optional timestamps for real-time replay. */
data class SceneSegment(
    val points: List<LatLon>,
    val ramp: List<Float>,
    val timesMillis: List<Long> = emptyList(),
)

enum class SceneMarkerKind { START, END, STOP, BOOKMARK, CURSOR }

data class SceneMarker(val kind: SceneMarkerKind, val position: LatLon)

enum class SceneAnnotationKind { PEAK, STOP }

/** A pill label anchored to a geographic point on the map (peak of the active metric, or stop duration). */
data class SceneAnnotation(
    val id: String,
    val kind: SceneAnnotationKind,
    val position: LatLon,
    val label: String,
)

data class SceneBounds(val minLatitude: Double, val minLongitude: Double, val maxLatitude: Double, val maxLongitude: Double)

/**
 * What a ride map shows, with no engine in it: the screens produce it, an adapter of [RideMap]
 * draws it. Swapping the map library costs an adapter, not a screen.
 */
data class RideMapScene(
    val segments: List<SceneSegment> = emptyList(),
    val markers: List<SceneMarker> = emptyList(),
    val bounds: SceneBounds? = null,
    /** "All my rides": every line of every ride's preview, uncoloured. */
    val previews: List<List<LatLon>> = emptyList(),
    /** Point-anchored pill annotations rendered natively on the map. */
    val annotations: List<SceneAnnotation> = emptyList(),
) {
    /** The segments with a line to draw, which number the map's route layers: a single fix has none. */
    val lines: List<SceneSegment> get() = segments.filter { it.points.size >= 2 }

    /** A replay needs the fixes' own times: never over preview lines or an untimed highlight. */
    val replayable: Boolean get() = segments.any { it.points.size >= 2 && it.timesMillis.size == it.points.size }
}

/** The colour ramp every layer uses, so switching layers does not change the route's colours. */
object RideRamp {
    /** Fraction and ARGB, slow and low to fast and high. */
    val STOPS: List<Pair<Float, Long>> = listOf(
        0f to 0xFF2979FF,
        0.35f to 0xFF00BFA5,
        0.6f to 0xFFFFD600,
        0.8f to 0xFFFF9100,
        1f to 0xFFFF1744,
    )

    fun colorAt(fraction: Float): Long {
        val f = fraction.coerceIn(0f, 1f)
        val upper = STOPS.indexOfFirst { it.first >= f }.coerceAtLeast(1)
        val (f0, c0) = STOPS[upper - 1]
        val (f1, c1) = STOPS[upper]
        if (f <= f0) return c0
        if (f >= f1) return c1
        val t = (f - f0) / (f1 - f0)
        fun channel(shift: Int): Long {
            val a = (c0 shr shift) and 0xFF
            val b = (c1 shr shift) and 0xFF
            return ((a + (b - a) * t).toLong() and 0xFF) shl shift
        }
        return 0xFF000000 or channel(16) or channel(8) or channel(0)
    }
}

object RideMapScenes {

    /** The detail's map: recorded pieces coloured over the whole ride's range, start, end, stops, marked spots and the chart cursor. */
    fun detail(ride: LoadedRide, coloring: RideColoring, cursor: Int?, stops: List<Stop>): RideMapScene {
        val segments = ride.pieces.map { it.fixes }
        val spots = ride.segments.filter { it.readable }.flatMap { it.events }
            .filterIsInstance<RideEvent.Marker>().filter { it.kind == MarkerKind.RIDER_BOOKMARK }
        val values = segments.map { values(it, coloring) }
        val all = values.flatten()
        val min = all.minOrNull() ?: 0.0
        val max = all.maxOrNull() ?: 0.0
        val sceneSegments = segments.zip(values) { fixes, v ->
            SceneSegment(
                points = fixes.map { it.position },
                ramp = v.map { RouteGeometry.rampFraction(it, min, max) },
                timesMillis = fixes.map { it.timeMillis },
            )
        }
        val flat = segments.flatten()
        // Drawn in order: a stop where the ride starts or ends must not hide the start or the end,
        // and a spot marked there stays on top because the rider put it.
        val markers = buildList {
            stops.forEach { add(SceneMarker(SceneMarkerKind.STOP, LatLon(it.latitude, it.longitude))) }
            flat.firstOrNull()?.let { add(SceneMarker(SceneMarkerKind.START, it.position)) }
            flat.lastOrNull()?.let { add(SceneMarker(SceneMarkerKind.END, it.position)) }
            spots.forEach { spot ->
                val latitude = spot.latitude ?: return@forEach
                val longitude = spot.longitude ?: return@forEach
                add(SceneMarker(SceneMarkerKind.BOOKMARK, LatLon(latitude, longitude)))
            }
            cursor?.let(flat::getOrNull)?.let { add(SceneMarker(SceneMarkerKind.CURSOR, it.position)) }
        }
        return RideMapScene(sceneSegments, markers, bounds(flat.map { it.position }))
    }

    /** The same scene with the cursor moved: the route is the same instance, so nothing redraws it. */
    fun withCursor(scene: RideMapScene, position: LatLon?): RideMapScene =
        scene.copy(markers = scene.markers.filter { it.kind != SceneMarkerKind.CURSOR } + listOfNotNull(position?.let { SceneMarker(SceneMarkerKind.CURSOR, it) }))

    fun all(rides: List<RideDocument>): RideMapScene {
        val previews = rides.flatMap { it.summary?.previewLines().orEmpty() }
        return RideMapScene(previews = previews, bounds = bounds(previews.flatten()))
    }

    fun bounds(points: List<LatLon>): SceneBounds? = if (points.isEmpty()) null else SceneBounds(
        points.minOf { it.latitude },
        points.minOf { it.longitude },
        points.maxOf { it.latitude },
        points.maxOf { it.longitude },
    )

    /** One value per fix: Doppler speed (or the implied one), altitude, or the estimated lean's size. */
    fun values(fixes: List<Fix>, coloring: RideColoring): List<Double> = when (coloring) {
        RideColoring.SPEED -> fixes.mapIndexed { i, fix ->
            fix.speedMps ?: if (i == 0) 0.0 else MotionDetector.impliedSpeed(fixes[i - 1], fix)
        }
        RideColoring.ALTITUDE -> {
            val known = fixes.mapNotNull { it.altitudeMeters }
            val fallback = known.firstOrNull() ?: 0.0
            var last = fallback
            fixes.map { fix -> (fix.altitudeMeters ?: last).also { last = it } }
        }
        RideColoring.LEAN -> {
            // One estimate per pair, kept in place: the pair ending at a fix gives that fix its lean.
            val aligned = Lean.aligned(fixes).map { abs(it ?: 0.0) }
            if (fixes.isEmpty()) emptyList() else listOf(aligned.firstOrNull() ?: 0.0) + aligned
        }
    }
}
