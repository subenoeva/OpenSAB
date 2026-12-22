package com.opensab.app.ui.rides.map.maplibre

import com.opensab.app.ui.rides.map.CameraFocus
import com.opensab.app.ui.rides.map.MapBackdrop
import com.opensab.app.ui.rides.map.MapCredits
import com.opensab.app.ui.rides.map.MapAttribution
import com.opensab.app.ui.rides.map.MapFraming
import com.opensab.app.ui.rides.map.MapSnapshotter
import com.opensab.app.ui.rides.map.SatelliteImagery
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.RememberObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.runtime.withFrameNanos
import com.opensab.app.ui.rides.map.MapTap
import com.opensab.app.ui.rides.map.ReplayCamera
import com.opensab.app.ui.rides.map.rememberMarkerPainters
import com.opensab.app.ui.rides.map.ReplayClock
import com.opensab.app.ui.rides.map.ReplaySample
import com.opensab.domain.geo.GeoMath
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.graphics.PointF
import android.view.ViewGroup
import androidx.compose.ui.graphics.graphicsLayer
import com.opensab.app.ui.rides.map.SceneAnnotation
import com.opensab.app.ui.rides.map.SceneAnnotationKind
import org.maplibre.android.style.layers.SymbolLayer
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SatelliteAlt
import com.opensab.domain.settings.RideMapLayer
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.opensab.app.BuildConfig
import com.opensab.app.R
import com.opensab.app.ui.rides.map.CanvasRideMap
import com.opensab.app.ui.rides.map.ReplaySpeed
import com.opensab.app.ui.rides.map.ReplayTimeline
import com.opensab.app.ui.rides.map.StreetMap
import com.opensab.app.ui.rides.map.StreetStyleStore
import com.opensab.app.ui.rides.map.StyleFileCache
import com.opensab.app.ui.rides.map.RideMapScene
import com.opensab.domain.geo.LatLon
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.snapshotFlow
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal data class MapStyleKey(val dark: Boolean, val imagery: SatelliteImagery?, val providerHash: Int)

/**
 * A reusable MapView + its loaded MapLibreMap and base style identity, owned by
 * [MapLibreRideMapEngine] while parked in the 1-slot pool and by [MapLibreRideMap] while checked out.
 */
internal class PooledMap(val view: MapView) {
    var map: MapLibreMap? = null
    var styleKey: MapStyleKey? = null
    var styleReady: Boolean = false
    var routeCount: Int = 0
    val annotationImageIds: MutableSet<String> = mutableSetOf()
}

/**
 * **Sole owner of the MapLibre runtime** and its 1-slot warm [MapView] pool: one-time start,
 * HTTP client (`OpenSAB/<version>` User-Agent), ambient tile cache, saved copies of the street
 * map's style, and pre-styled [MapView] reuse so opening a ride swaps only lightweight GeoJSON.
 * The only file that imports `org.maplibre`: swapping engines means replacing this file.
 */
class MapLibreRideMapEngine(
    private val context: Context,
    private val styles: StyleFileCache,
) {

    private var started = false

    /** Sole owner of background style-refresh and warmup coroutines for the process lifetime. */
    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, failure -> Log.e(failure, "Map background work failed") },
    )

    /**
     * 1-slot warm MapView pool (main thread only), populated when a styled MapView is released. The
     * parked view holds its Activity as context, so the Activity's end, a memory trim or the app
     * leaving the screen destroys it ([trim]).
     */
    private var parked: PooledMap? = null
    private var parkedLifecycle: Lifecycle? = null
    private val trimOnDestroy = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) trim() }
    private val trimOnMemory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) trim()
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Superseded by onTrimMemory")
        override fun onLowMemory() = trim()
    }

    /** Pre-built base style JSON per (dark, satellite, providerHash) so setStyle() starts in 0 ms. */
    private val prebuiltBase = ConcurrentHashMap<MapStyleKey, String>()

    private val http: OkHttpClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "OpenSAB/${BuildConfig.VERSION_NAME}").build())
        }
        .build()

    private val styleStore = StreetStyleStore(styles) { dark -> fetchStyle(dark) }

    /** Main thread only. */
    fun start() {
        if (started) return
        started = true
        context.applicationContext.registerComponentCallbacks(trimOnMemory)
        MapLibre.getInstance(context)
        HttpRequestUtil.setOkHttpClient(http)
        OfflineManager.getInstance(context).setMaximumAmbientCacheSize(CACHE_BYTES, object : OfflineManager.FileSourceCallback {
            override fun onSuccess() = Unit
            override fun onError(message: String) = Log.w("Map cache cap failed: %s", message)
        })
    }

    /**
     * Pre-warms MapLibre, loads the theme's style into memory, and pre-builds the base style JSON
     * off the main thread while the rider is still on the rides list. Main thread only.
     */
    fun warm(dark: Boolean, satellite: Boolean) {
        start()
        ioScope.launch {
            val provider = streetStyle(dark) ?: return@launch
            val variants: List<SatelliteImagery?> = if (satellite) SatelliteImagery.entries else listOf(null)
            for (imagery in variants) {
                val key = MapStyleKey(dark, imagery, provider.hashCode())
                prebuiltBase.computeIfAbsent(key) { MapStyleFactory.baseStyle(dark, provider, imagery) }
            }
        }
    }

    /** Returns the pre-built base style JSON if warmed, or builds and caches it on the caller's thread. */
    internal fun baseStyleJson(dark: Boolean, providerStyle: String?, imagery: SatelliteImagery?): String {
        val key = MapStyleKey(dark, imagery, providerStyle.hashCode())
        return prebuiltBase.computeIfAbsent(key) { MapStyleFactory.baseStyle(dark, providerStyle, imagery) }
    }

    /** Checks out an already-styled pooled [MapView] if idle and [poolable], or creates a fresh one. Main thread only. */
    internal fun acquire(viewContext: Context, poolable: Boolean = true): PooledMap {
        start()
        if (poolable) {
            val entry = parked
            if (entry != null) {
                parked = null
                parkedLifecycle?.removeObserver(trimOnDestroy)
                parkedLifecycle = null
                (entry.view.parent as? ViewGroup)?.removeView(entry.view)
                entry.view.layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                entry.view.requestLayout()
                return entry
            }
        }
        return PooledMap(
            MapView(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                onCreate(null)
            },
        )
    }

    /**
     * Clears ride geometry and returns a full-screen styled [MapView] to the 1-slot pool while its
     * [host] Activity is staying, or destroys it. Main thread only.
     */
    internal fun release(entry: PooledMap, poolable: Boolean, host: Activity?) {
        (entry.view.parent as? ViewGroup)?.removeView(entry.view)
        clearRideGeometry(entry)
        val hostLifecycle = (host as? LifecycleOwner)?.lifecycle
        val alive = host != null && hostLifecycle != null && hostLifecycle.currentState != Lifecycle.State.DESTROYED &&
            MapPool.activityAlive(host.isFinishing, host.isDestroyed, host.isChangingConfigurations)
        val release = MapPool.Release(poolable, slotFree = parked == null, styleReady = entry.styleReady && entry.map != null, activityAlive = alive)
        if (MapPool.shouldPark(release) && hostLifecycle != null) {
            parked = entry
            parkedLifecycle = hostLifecycle
            hostLifecycle.addObserver(trimOnDestroy)
        } else {
            entry.view.onDestroy()
        }
    }

    /** Destroys the parked [MapView], if any. Main thread only. */
    fun trim() {
        val entry = parked ?: return
        parked = null
        parkedLifecycle?.removeObserver(trimOnDestroy)
        parkedLifecycle = null
        (entry.view.parent as? ViewGroup)?.removeView(entry.view)
        entry.view.onDestroy()
    }

    /** Synchronous in-memory read so [StreetRideMap] skips the loading state once warmed. */
    fun cachedStreetStyle(dark: Boolean): String? = styleStore.peek(dark)

    /**
     * Cache-first street style for a theme: returns memory or disk immediately (refreshing in the
     * background once per session), and only waits on HTTP when no disk copy exists yet.
     */
    suspend fun streetStyle(dark: Boolean): String? = withContext(Dispatchers.IO) {
        styleStore.load(dark) { refresh -> ioScope.launch { refresh() } }
    }

    private fun fetchStyle(dark: Boolean): String? = try {
        http.newCall(Request.Builder().url(StreetMap.styleUrl(dark)).build()).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null.also { Log.w("Street map style answered HTTP %d", response.code) }
        }
    } catch (failure: IOException) {
        Log.w("Street map style unreachable: %s", failure.javaClass.simpleName)
        null
    }

    private companion object {
        const val CACHE_BYTES = 200L * 1_048_576L
    }
}

private sealed interface StreetStyle {
    data object Loading : StreetStyle
    data object Unavailable : StreetStyle
    data class Ready(val json: String) : StreetStyle
}

/**
 * A ride over streets. Until the provider's style arrives, and for good when it cannot be had, the
 * ride is drawn on its own: never a blank map.
 */
@Composable
internal fun StreetRideMap(
    engine: MapLibreRideMapEngine,
    scene: RideMapScene,
    modifier: Modifier,
    onTap: (MapTap) -> Unit,
    framing: MapFraming,
    controlsBottomPx: () -> Int,
    imagery: SatelliteImagery?,
    focus: CameraFocus? = null,
    onFocusConsumed: (Long) -> Unit = {},
    onReplayActiveChange: (Boolean) -> Unit = {},
    onPickLayer: ((RideMapLayer) -> Unit)? = null,
    calloutPosition: LatLon? = null,
    callout: (@Composable () -> Unit)? = null,
    replayHud: (@Composable (Int) -> Unit)? = null,
    onReplayPointChange: (Int?) -> Unit = {},
    poolable: Boolean = true,
    onSnapshotterReady: (MapSnapshotter?) -> Unit = {},
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val initial = remember(engine, dark) { engine.cachedStreetStyle(dark)?.let(StreetStyle::Ready) ?: StreetStyle.Loading }
    val style by produceState<StreetStyle>(initial, dark) {
        value = engine.streetStyle(dark)?.let(StreetStyle::Ready) ?: StreetStyle.Unavailable
    }
    when (val current = style) {
        is StreetStyle.Ready -> MapLibreRideMap(engine, scene, current.json, dark, imagery, modifier, onTap, framing, controlsBottomPx, focus, onFocusConsumed, onReplayActiveChange, onPickLayer, calloutPosition, callout, replayHud, onReplayPointChange, poolable, onSnapshotterReady)
        // While reading the disk style (< 5 ms), hold the theme background instead of flashing a 2D route.
        StreetStyle.Loading -> Box(modifier.background(MaterialTheme.colorScheme.background))
        // Without any cached or network style, fall back to the offline vector trace.
        // The cursor's reading stays in sight, under the top margin, as on the own trace.
        StreetStyle.Unavailable -> Box(modifier) {
            LaunchedEffect(focus?.id) { focus?.let { onFocusConsumed(it.id) } }
            CanvasRideMap(scene, Modifier.fillMaxSize(), onTap, framing, controlsBottomPx)
            if (callout != null && calloutPosition != null) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .offset { IntOffset(0, framing.topPx) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) { callout() }
            }
        }
    }
}

/** MapLibre with the street map under the ride, the route a layer of the same style. */
@Composable
private fun MapLibreRideMap(
    engine: MapLibreRideMapEngine,
    scene: RideMapScene,
    providerStyle: String?,
    dark: Boolean,
    imagery: SatelliteImagery?,
    modifier: Modifier,
    onTap: (MapTap) -> Unit,
    framing: MapFraming,
    controlsBottomPx: () -> Int,
    focus: CameraFocus?,
    onFocusConsumed: (Long) -> Unit,
    onReplayActiveChange: (Boolean) -> Unit,
    onPickLayer: ((RideMapLayer) -> Unit)?,
    calloutPosition: LatLon?,
    callout: (@Composable () -> Unit)?,
    replayHud: (@Composable (Int) -> Unit)?,
    onReplayPointChange: (Int?) -> Unit,
    poolable: Boolean,
    onSnapshotterReady: (MapSnapshotter?) -> Unit,
) {
    val satellite = imagery != null
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tap by rememberUpdatedState(onTap)
    val lease = remember(engine, poolable) { MapLease(engine, context, poolable) }
    val pooled = lease.pooled
    val mapView = pooled.view
    var map by remember(pooled) { mutableStateOf(pooled.map) }
    val targetStyleKey = remember(dark, imagery, providerStyle) { MapStyleKey(dark, imagery, providerStyle.hashCode()) }
    // Starts at 1 if the pooled MapView already has the exact base style loaded: 0 ms setStyle wait!
    var styleLoads by remember(pooled) { mutableIntStateOf(if (pooled.styleKey == targetStyleKey && pooled.styleReady) 1 else 0) }

    DisposableEffect(lifecycle, pooled) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
        }
    }
    val snapshotCallback by rememberUpdatedState(onSnapshotterReady)
    DisposableEffect(map) {
        val ready = map
        snapshotCallback(ready?.let { m -> MapSnapshotter { cb -> m.snapshot { cb(it) } } })
        onDispose { snapshotCallback(null) }
    }
    LaunchedEffect(pooled) {
        mapView.getMapAsync { ready ->
            configureMap(ready)
            pooled.map = ready
            map = ready
        }
    }
    DisposableEffect(map) {
        val ready = map ?: return@DisposableEffect onDispose {}
        val touchPx = TAP_TOLERANCE_DP * mapView.resources.displayMetrics.density
        val clickListener = MapLibreMap.OnMapClickListener { point ->
            val screen = ready.projection.toScreenLocation(point)
            val hit = ready.queryRenderedFeatures(screen, ANNOTATIONS_PEAK, ANNOTATIONS_STOP).firstOrNull()
            val lat = hit?.getNumberProperty("lat")?.toDouble()
            val lon = hit?.getNumberProperty("lon")?.toDouble()
            val position = if (lat != null && lon != null) LatLon(lat, lon) else LatLon(point.latitude, point.longitude)
            // What a fingertip covers at this zoom, in metres.
            val edge = ready.projection.fromScreenLocation(PointF(screen.x + touchPx, screen.y))
            val tolerance = GeoMath.haversineMeters(LatLon(point.latitude, point.longitude), LatLon(edge.latitude, edge.longitude))
            tap(MapTap(position, tolerance))
            true
        }
        ready.addOnMapClickListener(clickListener)
        onDispose { ready.removeOnMapClickListener(clickListener) }
    }

    // Only reload the heavy base style when theme or streets/satellite actually changes;
    // ride geometry and metric colouring swap dynamically in < 5 ms without calling setStyle().
    LaunchedEffect(map, targetStyleKey) {
        val ready = map ?: return@LaunchedEffect
        if (pooled.styleKey == targetStyleKey && pooled.styleReady && ready.loadedStyle() != null) {
            if (styleLoads == 0) styleLoads = 1
            return@LaunchedEffect
        }
        val baseJson = withContext(Dispatchers.Default) { engine.baseStyleJson(dark, providerStyle, imagery) }
        pooled.styleKey = targetStyleKey
        pooled.styleReady = false
        pooled.routeCount = 0
        pooled.annotationImageIds.clear()
        ready.setStyle(Style.Builder().fromJson(baseJson)) { loaded ->
            attachAnnotationLayers(loaded)
            attachReplayLayer(loaded)
            pooled.styleReady = true
            styleLoads++
        }
    }

    // Dynamic ride geometry: updates previews, coloured route segments, and markers together on the
    // live style so route and markers appear on the exact same frame without calling setStyle().
    var geometryReady by remember(pooled) { mutableStateOf(false) }
    LaunchedEffect(map, styleLoads, scene.segments, scene.previews, dark) {
        val style = map?.loadedStyle() ?: return@LaunchedEffect
        val previewsJson = withContext(Dispatchers.Default) { MapStyleFactory.previewsGeoJson(scene.previews) }
        val segmentsData = withContext(Dispatchers.Default) {
            scene.segments.map { seg ->
                MapStyleFactory.segmentGeoJson(seg.points) to MapStyleFactory.segmentGradientJson(seg.points, seg.ramp)
            }
        }
        val markersJson = MapStyleFactory.markers(scene)
        applyRideGeometry(style, pooled, previewsJson, segmentsData, dark, satellite)
        style.getSourceAs<GeoJsonSource>("markers")?.setGeoJson(markersJson)
        geometryReady = true
    }
    // Lightweight cursor-only update: only runs after initial geometry is painted, so markers never
    // pop in ahead of the route line.
    LaunchedEffect(map, styleLoads, geometryReady, scene.markers) {
        if (!geometryReady) return@LaunchedEffect
        map?.loadedStyle()?.getSourceAs<GeoJsonSource>("markers")?.setGeoJson(MapStyleFactory.markers(scene))
    }
    // The bottom edge holds the replay button and the attribution: the route is framed above them.
    val density = LocalDensity.current
    // Start, end and stops are images of the style: added again whenever a style loads.
    val markerPainters = rememberMarkerPainters()
    val markerBitmaps = remember(density, markerPainters) { renderMarkerBitmaps(markerPainters, density) }
    LaunchedEffect(map, styleLoads, markerBitmaps) {
        val style = map?.loadedStyle() ?: return@LaunchedEffect
        markerBitmaps.forEach { (id, bitmap) -> style.addImage(id, bitmap) }
    }
    // Native GPU pill annotations (active metric peak + zoom-gated stop durations).
    LaunchedEffect(map, styleLoads, geometryReady, scene.annotations, density.density) {
        if (!geometryReady) return@LaunchedEffect
        val style = map?.loadedStyle() ?: return@LaunchedEffect
        val annotations = scene.annotations
        val bitmaps = withContext(Dispatchers.Default) {
            annotations.map { ann ->
                MapStyleFactory.annotationImageId(ann.id) to MapAnnotationBitmap.render(ann.label, ann.kind, density.density)
            }
        }
        val peaksJson = withContext(Dispatchers.Default) {
            MapStyleFactory.annotationsGeoJson(annotations.filter { it.kind == SceneAnnotationKind.PEAK })
        }
        val stopsJson = withContext(Dispatchers.Default) {
            MapStyleFactory.annotationsGeoJson(annotations.filter { it.kind == SceneAnnotationKind.STOP })
        }
        applyRideAnnotations(style, pooled, bitmaps, peaksJson, stopsJson)
    }
    val side = with(density) { FRAME_SIDE.roundToPx() }
    val bottom = with(density) { FRAME_BOTTOM.roundToPx() }
    // Current Compose layout size of this AndroidView: prevents framing against a stale size left
    // over when a pooled MapView moves between a 180 dp preview card and a full-screen detail.
    var viewSize by remember(pooled) { mutableStateOf(IntSize.Zero) }
    // Framed again for a new route, a new resting height of the sheet or a recentre, never for the
    // cursor: the first time it jumps there, after that it eases.
    // A replay owns the camera while it runs; when it ends the route is framed again.
    var recentres by remember { mutableIntStateOf(0) }
    var framed by remember { mutableStateOf(false) }
    var replay by remember { mutableStateOf<Job?>(null) }
    val replaying = replay != null
    var replayPaused by remember { mutableStateOf(false) }
    var replayScrubbing by remember { mutableStateOf(false) }
    var replaySpeed by remember { mutableStateOf(ReplaySpeed.X1) }
    var replayProgress by remember { mutableFloatStateOf(0f) }
    var replayIndex by remember { mutableStateOf<Int?>(null) }
    val replaySeek = remember { java.util.concurrent.atomic.AtomicReference<Float?>(null) }
    val onReplayActive by rememberUpdatedState(onReplayActiveChange)
    val onReplayPoint by rememberUpdatedState(onReplayPointChange)
    val currentFraming by rememberUpdatedState(framing)
    val currentControlsBottom by rememberUpdatedState(controlsBottomPx)
    val replayBarReservePx = with(density) { 116.dp.toPx() }
    val heldState by rememberUpdatedState(replayPaused || replayScrubbing)
    val speedState by rememberUpdatedState(replaySpeed)
    LaunchedEffect(replaying) { onReplayActive(replaying) }
    // While a replay runs, back stops it instead of leaving the screen.
    BackHandler(enabled = replaying) { replay?.cancel() }
    // Followed, not keyed on: a key read here would recompose the whole map on every replay frame.
    LaunchedEffect(Unit) { snapshotFlow { replayIndex }.collect { onReplayPoint(it) } }
    // Set by a pan or a pinch, cleared by every framing: "Recentrar" shows only while it is set.
    var moved by remember { mutableStateOf(false) }
    val currentCalloutPos by rememberUpdatedState(calloutPosition)
    val projectedCallout = remember { mutableStateOf<PointF?>(null) }
    DisposableEffect(map) {
        val ready = map ?: return@DisposableEffect onDispose {}
        val moveListener = MapLibreMap.OnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) moved = true
        }
        val cameraMoveListener = MapLibreMap.OnCameraMoveListener {
            val pos = currentCalloutPos
            projectedCallout.value = pos?.let { ready.projection.toScreenLocation(LatLng(it.latitude, it.longitude)) }
        }
        ready.addOnCameraMoveStartedListener(moveListener)
        ready.addOnCameraMoveListener(cameraMoveListener)
        onDispose {
            ready.removeOnCameraMoveStartedListener(moveListener)
            ready.removeOnCameraMoveListener(cameraMoveListener)
        }
    }
    LaunchedEffect(map, calloutPosition, viewSize, framed) {
        val ready = map
        val pos = calloutPosition
        projectedCallout.value = if (ready != null && pos != null) {
            ready.projection.toScreenLocation(LatLng(pos.latitude, pos.longitude))
        } else {
            null
        }
    }
    val consumeFocus by rememberUpdatedState(onFocusConsumed)
    LaunchedEffect(map, focus?.id) {
        val ready = map ?: return@LaunchedEffect
        val target = focus ?: return@LaunchedEffect
        consumeFocus(target.id)
        replay?.cancel()
        moved = true
        val camera = CameraPosition.Builder()
            .target(LatLng(target.position.latitude, target.position.longitude))
            .zoom(maxOf(ready.cameraPosition.zoom, HIGHLIGHT_ZOOM))
            .build()
        ready.easeCamera(CameraUpdateFactory.newCameraPosition(camera), CAMERA_MILLIS)
    }
    val styleLoaded = styleLoads > 0
    LaunchedEffect(map, styleLoaded, viewSize, framing.key(scene.bounds), framing.settled, recentres, replaying) {
        val ready = map ?: return@LaunchedEffect
        val bounds = scene.bounds ?: return@LaunchedEffect
        if (!styleLoaded || replaying || !framing.settled || viewSize.width == 0 || viewSize.height == 0) return@LaunchedEffect
        moved = false
        // Wait until the Android MapView has actually laid out at the current Compose slot size;
        // cancelled with this effect, so it never frames a map this composable has let go.
        mapView.awaitSize(viewSize.width, viewSize.height)
        val insets = framing.insets(mapView.height, side, bottom - side)
        val latLngBounds = LatLngBounds.from(bounds.maxLatitude, bounds.maxLongitude, bounds.minLatitude, bounds.minLongitude)
        // Fitted flat (bearing = 0, tilt = 0) before applying INITIAL_TILT: MapLibre's
        // cameraForLatLngs projects the bounds through the *current* zoom's perspective frustum
        // when pitch > 0, which blows up the box by several zoom levels when exiting replay
        // (z = 15.8) or recentering from a close zoom. Keeping the padding in the camera centres
        // the route in what the sheet and top bar leave visible, not in the whole view.
        val flat = ready.getCameraForLatLngBounds(latLngBounds, intArrayOf(side, insets.topPx, side, insets.bottomPx), 0.0, 0.0)
        val padding = doubleArrayOf(side.toDouble(), insets.topPx.toDouble(), side.toDouble(), insets.bottomPx.toDouble())
        val update = if (flat != null) {
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder(flat).bearing(0.0).tilt(INITIAL_TILT).padding(padding).build(),
            )
        } else {
            CameraUpdateFactory.newLatLngBounds(latLngBounds, side, insets.topPx, side, insets.bottomPx)
        }
        if (framed) {
            ready.easeCamera(update, CAMERA_MILLIS)
        } else {
            if (flat != null) {
                val start = CameraPosition.Builder(flat)
                    .bearing(0.0)
                    .padding(padding)
                    .tilt(SETTLE_START_TILT)
                    .zoom((flat.zoom - SETTLE_ZOOM_DELTA).coerceAtLeast(1.0))
                    .build()
                ready.moveCamera(CameraUpdateFactory.newCameraPosition(start))
                framed = true
                ready.easeCamera(update, SETTLE_CAMERA_MILLIS)
            } else {
                ready.moveCamera(update)
                framed = true
            }
        }
    }
    // While the sheet moves, only the padding follows it, so the route slides along without a zoom
    // that trembles; once it rests, the framing above eases the zoom. Not after a pan or a pinch,
    // which would drag the rider's view, nor during a replay, which owns the camera.
    LaunchedEffect(map, framed, replaying, moved) {
        val ready = map ?: return@LaunchedEffect
        if (!framed || replaying || moved) return@LaunchedEffect
        snapshotFlow { currentControlsBottom() }
            .distinctUntilChanged()
            // The height it starts at is the one the camera is already framed for, and a padding
            // update now would cut short the framing's own ease.
            .drop(1)
            .collect { sheetPx ->
                if (mapView.height == 0) return@collect
                val insets = currentFraming.following(sheetPx).insets(mapView.height, side, bottom - side)
                ready.moveCamera(
                    CameraUpdateFactory.paddingTo(side.toDouble(), insets.topPx.toDouble(), side.toDouble(), insets.bottomPx.toDouble()),
                )
            }
    }

    val scope = rememberCoroutineScope()
    val backdropColor = MaterialTheme.colorScheme.background
    var calloutSize by remember { mutableStateOf(IntSize.Zero) }
    val calloutEdgePadPx = with(density) { 12.dp.toPx() }
    val calloutAnchorGapPx = with(density) { 12.dp.toPx() }
    Box(modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize().onSizeChanged { viewSize = it },
        )
        // Projected Compose callout anchored directly above the active cursor point on the map.
        // Reads projectedCallout.value only in offset/graphicsLayer so 90 Hz camera moves never recompose.
        if (callout != null && calloutPosition != null && !replaying) {
            Box(
                Modifier
                    .onSizeChanged { calloutSize = it }
                    .offset {
                        val pt = projectedCallout.value
                        val visibleBottom = (viewSize.height - controlsBottomPx()).toFloat()
                        val visibleTop = framing.topPx.toFloat()
                        val inBounds = pt != null &&
                            calloutSize.width > 0 && calloutSize.height > 0 &&
                            pt.x in -24f..(viewSize.width + 24f) &&
                            pt.y in visibleTop..visibleBottom
                        if (inBounds) {
                            val maxX = (viewSize.width - calloutSize.width - calloutEdgePadPx).coerceAtLeast(calloutEdgePadPx)
                            val x = (pt.x - calloutSize.width / 2f).coerceIn(calloutEdgePadPx, maxX)
                            val maxY = (visibleBottom - calloutSize.height).coerceAtLeast(visibleTop)
                            val y = (pt.y - calloutSize.height - calloutAnchorGapPx).coerceIn(visibleTop, maxY)
                            IntOffset(x.roundToInt(), y.roundToInt())
                        } else {
                            IntOffset(-10_000, -10_000)
                        }
                    }
                    .graphicsLayer {
                        val pt = projectedCallout.value
                        val visibleBottom = (viewSize.height - controlsBottomPx()).toFloat()
                        val visibleTop = framing.topPx.toFloat()
                        val inBounds = pt != null &&
                            calloutSize.width > 0 && calloutSize.height > 0 &&
                            pt.x in -24f..(viewSize.width + 24f) &&
                            pt.y in visibleTop..visibleBottom
                        alpha = if (inBounds) 1f else 0f
                    },
            ) {
                callout()
            }
        }
        // Clean dark veil until MapLibre has loaded its style, painted the ride geometry, and framed
        // the camera at the true layout size — one crisp reveal, never staggered markers or stale framing.
        AnimatedVisibility(
            visible = styleLoads == 0 || !geometryReady || (scene.bounds != null && !framed),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().background(backdropColor))
        }
        AnimatedVisibility(
            visible = replaying,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset { IntOffset(0, -controlsBottomPx()) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (replayHud != null) ReplayHud(index = { replayIndex }, hud = replayHud)
                ReplayControlsBar(
                    paused = replayPaused,
                    progress = { replayProgress },
                    speed = replaySpeed,
                    onTogglePause = { replayPaused = !replayPaused },
                    onSeek = { fraction ->
                        replayScrubbing = true
                        replayProgress = fraction
                        replaySeek.set(fraction)
                    },
                    onSeekFinished = { replayScrubbing = false },
                    onCycleSpeed = { replaySpeed = replaySpeed.next() },
                    onStop = { replay?.cancel() },
                )
            }
        }
        AnimatedVisibility(
            visible = !replaying,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                // Quiet legal info button tucked into the bottom-left corner, always above the sheet.
                MapAttribution(
                    MapCredits.of(if (imagery != null) MapBackdrop.Satellite(imagery) else MapBackdrop.Streets),
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset { IntOffset(0, -controlsBottomPx()) }
                        .padding(12.dp),
                )
                // All interactive map controls grouped in one thumb-zone rail on the bottom-right.
                if (scene.segments.isNotEmpty() || onPickLayer != null) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset { IntOffset(0, -controlsBottomPx()) }
                            .padding(12.dp),
                    ) {
                        if (scene.segments.isNotEmpty()) {
                            AnimatedVisibility(
                                visible = moved,
                                enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.85f),
                                exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f),
                            ) {
                                FilledTonalIconButton(
                                    onClick = {
                                        replay?.cancel()
                                        moved = false
                                        recentres++
                                    },
                                ) {
                                    Icon(Icons.Filled.CenterFocusStrong, contentDescription = stringResource(R.string.rides_cd_recenter))
                                }
                            }
                        }
                        if (onPickLayer != null) {
                            FilledTonalIconButton(onClick = { onPickLayer(if (satellite) RideMapLayer.STREETS else RideMapLayer.SATELLITE) }) {
                                Icon(
                                    if (satellite) Icons.Default.Map else Icons.Default.SatelliteAlt,
                                    contentDescription = stringResource(if (satellite) R.string.rides_cd_map_show_streets else R.string.rides_cd_map_show_satellite),
                                )
                            }
                        }
                        if (scene.replayable) {
                            FilledTonalIconButton(
                                onClick = {
                                    val ready = map ?: return@FilledTonalIconButton
                                    replayPaused = false
                                    replayScrubbing = false
                                    replayProgress = 0f
                                    replay = scope.launch {
                                        try {
                                            runReplay(
                                                map = ready,
                                                scene = scene,
                                                zoom = ReplayCamera.zoom(imagery),
                                                isHeld = { heldState },
                                                speed = { speedState },
                                                consumeSeek = { replaySeek.getAndSet(null) },
                                                cameraPadding = {
                                                    val h = mapView.height.toDouble()
                                                    val top = currentFraming.topPx.toDouble()
                                                    val rawBottom = currentControlsBottom().toDouble() + replayBarReservePx
                                                    val maxBottom = (h * 0.82 - top).coerceAtLeast(0.0)
                                                    top to rawBottom.coerceIn(0.0, maxBottom)
                                                },
                                                onProgress = { progress, pointIndex ->
                                                    replayProgress = progress
                                                    replayIndex = pointIndex
                                                },
                                            )
                                        } finally {
                                            // Cancelled on the way out, this runs after the map went back to the pool.
                                            if (!lease.released) ready.loadedStyle()?.getSourceAs<GeoJsonSource>(REPLAY)?.setGeoJson(EMPTY_COLLECTION)
                                            replayPaused = false
                                            replayScrubbing = false
                                            replayProgress = 0f
                                            replayIndex = null
                                            replay = null
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.rides_cd_replay),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The replay's reading, in a scope of its own: it changes with the point, not with every frame. */
@Composable
private fun ReplayHud(index: () -> Int?, hud: @Composable (Int) -> Unit) {
    index()?.let { hud(it) }
}

/** [progress] is read by the slider alone, so the bar's buttons stay put while it moves. */
@Composable
private fun ReplayControlsBar(
    paused: Boolean,
    progress: () -> Float,
    speed: ReplaySpeed,
    onTogglePause: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onCycleSpeed: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = onTogglePause) {
                Icon(
                    imageVector = if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = stringResource(if (paused) R.string.rides_cd_replay_resume else R.string.rides_cd_replay_pause),
                )
            }
            ReplaySlider(progress, onSeek, onSeekFinished, Modifier.weight(1f))
            TextButton(onClick = onCycleSpeed) {
                Text(speed.label)
            }
            IconButton(onClick = onStop) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.rides_cd_replay_stop))
            }
        }
    }
}

@Composable
private fun ReplaySlider(progress: () -> Float, onSeek: (Float) -> Unit, onSeekFinished: () -> Unit, modifier: Modifier) {
    Slider(
        value = progress().coerceIn(0f, 1f),
        onValueChange = onSeek,
        onValueChangeFinished = onSeekFinished,
        modifier = modifier,
    )
}

private fun configureMap(ready: MapLibreMap) {
    ready.uiSettings.isAttributionEnabled = false
    ready.uiSettings.isLogoEnabled = false
    ready.uiSettings.isCompassEnabled = false
    ready.setMaxZoomPreference(18.0)
}

private fun attachAnnotationLayers(loaded: Style) {
    if (loaded.getSource(ANNOTATIONS_STOP) == null) loaded.addSource(GeoJsonSource(ANNOTATIONS_STOP))
    if (loaded.getLayer(ANNOTATIONS_STOP) == null) {
        loaded.addLayer(
            SymbolLayer(ANNOTATIONS_STOP, ANNOTATIONS_STOP).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconOffset(arrayOf(0f, -10f)),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(false),
            ).apply { setMinZoom(STOP_ANNOTATIONS_MIN_ZOOM) },
        )
    }
    if (loaded.getSource(ANNOTATIONS_PEAK) == null) loaded.addSource(GeoJsonSource(ANNOTATIONS_PEAK))
    if (loaded.getLayer(ANNOTATIONS_PEAK) == null) {
        loaded.addLayer(
            SymbolLayer(ANNOTATIONS_PEAK, ANNOTATIONS_PEAK).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconOffset(arrayOf(0f, -10f)),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(false),
            ),
        )
    }
}

private fun applyRideAnnotations(
    style: Style,
    entry: PooledMap,
    bitmaps: List<Pair<String, android.graphics.Bitmap>>,
    peaksJson: String,
    stopsJson: String,
) {
    attachAnnotationLayers(style)
    // New images first, then the features that use them, and only then the old images go: no frame
    // ever points at an image that is not there.
    for ((id, bitmap) in bitmaps) {
        style.addImage(id, bitmap)
        entry.annotationImageIds.add(id)
    }
    style.getSourceAs<GeoJsonSource>(ANNOTATIONS_PEAK)?.setGeoJson(peaksJson)
    style.getSourceAs<GeoJsonSource>(ANNOTATIONS_STOP)?.setGeoJson(stopsJson)
    val stale = entry.annotationImageIds - bitmaps.mapTo(mutableSetOf()) { it.first }
    stale.forEach { style.removeImage(it) }
    entry.annotationImageIds.removeAll(stale)
}

private fun attachReplayLayer(loaded: Style) {
    if (loaded.getSource(REPLAY) == null) loaded.addSource(GeoJsonSource(REPLAY))
    if (loaded.getLayer(REPLAY) == null) {
        loaded.addLayer(
            CircleLayer(REPLAY, REPLAY).withProperties(
                PropertyFactory.circleRadius(9f),
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleStrokeColor("#2979FF"),
                PropertyFactory.circleStrokeWidth(4f),
            ),
        )
    }
}

private fun clearRideGeometry(entry: PooledMap) {
    entry.map?.cancelTransitions()
    val style = entry.map?.loadedStyle() ?: return
    for (i in 0 until entry.routeCount) {
        val id = "route-$i"
        style.removeLayer(id)
        style.removeLayer("$id-casing")
        style.removeSource(id)
    }
    entry.routeCount = 0
    style.getSourceAs<GeoJsonSource>("previews")?.setGeoJson(EMPTY_COLLECTION)
    style.getSourceAs<GeoJsonSource>("markers")?.setGeoJson(EMPTY_COLLECTION)
    style.getSourceAs<GeoJsonSource>(ANNOTATIONS_PEAK)?.setGeoJson(EMPTY_COLLECTION)
    style.getSourceAs<GeoJsonSource>(ANNOTATIONS_STOP)?.setGeoJson(EMPTY_COLLECTION)
    entry.annotationImageIds.forEach { style.removeImage(it) }
    entry.annotationImageIds.clear()
    style.getSourceAs<GeoJsonSource>(REPLAY)?.setGeoJson(EMPTY_COLLECTION)
}

private fun applyRideGeometry(
    style: Style,
    entry: PooledMap,
    previewsJson: String,
    segments: List<Pair<String, String>>,
    dark: Boolean,
    satellite: Boolean,
) {
    style.getSourceAs<GeoJsonSource>("previews")?.setGeoJson(previewsJson)
    // Remove excess segment layers if the new ride has fewer segments.
    for (i in segments.size until entry.routeCount) {
        val id = "route-$i"
        style.removeLayer(id)
        style.removeLayer("$id-casing")
        style.removeSource(id)
    }
    val casingColor = MapStyleFactory.routeCasingColor(dark, satellite)
    val casingWidth = Expression.raw(MapStyleFactory.routeCasingWidthJson())
    val lineWidth = Expression.raw(MapStyleFactory.routeLineWidthJson())
    segments.forEachIndexed { i, (geoJson, gradientJson) ->
        val id = "route-$i"
        val existingSource = style.getSourceAs<GeoJsonSource>(id)
        if (existingSource != null) {
            existingSource.setGeoJson(geoJson)
        } else {
            style.addSource(GeoJsonSource(id, geoJson, GeoJsonOptions().withLineMetrics(true)))
        }
        val casingId = "$id-casing"
        val existingCasing = style.getLayerAs<LineLayer>(casingId)
        if (existingCasing != null) {
            existingCasing.setProperties(PropertyFactory.lineColor(casingColor))
        } else {
            val casing = LineLayer(casingId, id).withProperties(
                PropertyFactory.lineColor(casingColor),
                PropertyFactory.lineWidth(casingWidth),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            style.addLayerBelow(casing, MapStyleFactory.MARKER_ICONS_LAYER)
        }
        val gradientExpr = Expression.raw(gradientJson)
        val existingLine = style.getLayerAs<LineLayer>(id)
        if (existingLine != null) {
            existingLine.setProperties(PropertyFactory.lineGradient(gradientExpr))
        } else {
            val line = LineLayer(id, id).withProperties(
                PropertyFactory.lineWidth(lineWidth),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineGradient(gradientExpr),
            )
            style.addLayerBelow(line, MapStyleFactory.MARKER_ICONS_LAYER)
        }
    }
    entry.routeCount = segments.size
}

private fun MapLibreMap.loadedStyle(): Style? = style?.takeIf { it.isFullyLoaded }

private const val EMPTY_COLLECTION = """{"type":"FeatureCollection","features":[]}"""

private suspend fun runReplay(
    map: MapLibreMap,
    scene: RideMapScene,
    zoom: Double,
    isHeld: () -> Boolean,
    speed: () -> ReplaySpeed,
    consumeSeek: () -> Float?,
    cameraPadding: () -> Pair<Double, Double>,
    onProgress: (Float, Int) -> Unit,
) {
    val points = scene.segments.flatMap { it.points }
    val times = scene.segments.flatMap { it.timesMillis }
    val timeline = ReplayTimeline.build(points, times) ?: return
    val clock = ReplayClock(timeline.durationMillis)
    val first = timeline.sample(0L)
    var bearing = first.bearingDegrees
    var frames = 0

    fun render(sample: ReplaySample, snapBearing: Boolean) {
        bearing = if (snapBearing) {
            sample.bearingDegrees
        } else {
            ReplayTimeline.lerpBearing(bearing, sample.bearingDegrees, REPLAY_BEARING_DAMPING)
        }
        val (topPad, bottomPad) = cameraPadding()
        val target = LatLng(sample.position.latitude, sample.position.longitude)
        map.loadedStyle()?.getSourceAs<GeoJsonSource>(REPLAY)
            ?.setGeoJson(Point.fromLngLat(sample.position.longitude, sample.position.latitude))
        val camera = CameraPosition.Builder()
            .target(target)
            .zoom(zoom)
            .tilt(REPLAY_TILT)
            .bearing(bearing)
            .padding(0.0, topPad, 0.0, bottomPad)
            .build()
        map.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
    }

    var lastPadding = cameraPadding()
    render(first, snapBearing = true)
    onProgress(0f, first.index)

    // One step per drawn frame: in time with the display, and still while the app is not drawing.
    var lastNanos = withFrameNanos { it }
    while (true) {
        val now = withFrameNanos { it }
        val dtMillis = (now - lastNanos) / 1_000_000.0
        lastNanos = now

        val seek = consumeSeek()
        if (seek != null) {
            clock.seek(seek)
            val sample = timeline.sample(clock.elapsedMillis.toLong())
            lastPadding = cameraPadding()
            render(sample, snapBearing = true)
            onProgress(clock.fraction, sample.index)
            continue
        }
        if (isHeld()) {
            val pad = cameraPadding()
            if (pad != lastPadding) {
                lastPadding = pad
                render(timeline.sample(clock.elapsedMillis.toLong()), snapBearing = true)
            }
            continue
        }

        val before = clock.elapsedMillis
        val finished = clock.advance(dtMillis, speed().factor, held = false)
        if (clock.elapsedMillis == before) continue
        val sample = timeline.sample(clock.elapsedMillis.toLong())
        lastPadding = cameraPadding()
        render(sample, snapBearing = false)
        frames++
        if (frames % 3 == 0 || finished) onProgress(clock.fraction, sample.index)
        if (finished) return
    }
}

/** A [MapView] taken from the engine and given back exactly once, also when its composition is abandoned. */
private class MapLease(
    private val engine: MapLibreRideMapEngine,
    context: Context,
    private val poolable: Boolean,
) : RememberObserver {
    private val host = context.findActivity()
    val pooled: PooledMap = engine.acquire(context, poolable)
    var released = false
        private set

    override fun onRemembered() = Unit
    override fun onForgotten() = release()
    override fun onAbandoned() = release()

    private fun release() {
        if (released) return
        released = true
        engine.release(pooled, poolable, host)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Suspends until this view has been laid out at [width] x [height]. */
private suspend fun View.awaitSize(width: Int, height: Int) {
    if (this.width == width && this.height == height) return
    suspendCancellableCoroutine { continuation ->
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.width == width && v.height == height) {
                    v.removeOnLayoutChangeListener(this)
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
        addOnLayoutChangeListener(listener)
        continuation.invokeOnCancellation { post { removeOnLayoutChangeListener(listener) } }
    }
}

private const val REPLAY = "replay"
private const val ANNOTATIONS_PEAK = "annotations-peak"
private const val ANNOTATIONS_STOP = "annotations-stop"
private const val STOP_ANNOTATIONS_MIN_ZOOM = 11.5f
private val FRAME_SIDE = 32.dp
private val FRAME_BOTTOM = 72.dp
private const val CAMERA_MILLIS = 600
private const val INITIAL_TILT = 30.0
private const val SETTLE_START_TILT = 16.0
private const val SETTLE_ZOOM_DELTA = 0.14
private const val SETTLE_CAMERA_MILLIS = 420
private const val HIGHLIGHT_ZOOM = 14.5
private const val REPLAY_TILT = 50.0
private const val TAP_TOLERANCE_DP = 24f
private const val REPLAY_BEARING_DAMPING = 0.08
