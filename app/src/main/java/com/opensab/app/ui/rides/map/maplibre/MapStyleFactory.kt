package com.opensab.app.ui.rides.map.maplibre

import com.opensab.app.ui.rides.map.RideMapScene
import com.opensab.app.ui.rides.map.RideRamp
import com.opensab.app.ui.rides.map.SatelliteImagery
import com.opensab.app.ui.rides.map.SceneAnnotation
import com.opensab.app.ui.rides.map.SceneMarkerKind
import com.opensab.app.ui.rides.map.StreetMap
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

import java.util.concurrent.ConcurrentHashMap

/**
 * The map style as JSON, from the scene, the theme and the street map's style. Pure: no MapLibre
 * import. Start, end and stops are images the map adds at runtime and the cursor is a circle, so the
 * route needs no fonts or sprite of its own.
 */
object MapStyleFactory {

    private const val MAX_STOPS = 200
    private const val MARKER_IMAGE = "marker-"

    /** The lowest marker layer: a route segment added at runtime goes right under it, below every marker. */
    const val MARKER_ICONS_LAYER = "marker-icons"
    private const val SATELLITE = "satellite"
    private const val SATELLITE_FALLBACK = "satellite-fallback"
    private const val TERRAIN_DEM = "terrain-dem"
    private const val HILLSHADE = "hillshade"
    private const val BUILDING_3D = "building-3d"
    private val parsedBaseCache = ConcurrentHashMap<Int, JsonObject>()

    private fun parseBase(providerStyle: String?): JsonObject? {
        if (providerStyle == null) return null
        val key = providerStyle.hashCode()
        parsedBaseCache[key]?.let { return it }
        val parsed = try {
            Json.parseToJsonElement(providerStyle) as? JsonObject
        } catch (notJson: SerializationException) {
            null
        }
        if (parsed != null) {
            if (parsedBaseCache.size > 4) parsedBaseCache.clear()
            parsedBaseCache[key] = parsed
        }
        return parsed
    }

    /** Roads and labels restyled for high contrast over orthoimagery, regardless of UI theme. */
    private fun styleOverImagery(layer: JsonObject): JsonObject {
        val id = (layer["id"] as? JsonPrimitive)?.content.orEmpty()
        val type = (layer["type"] as? JsonPrimitive)?.content
        val sourceLayer = (layer["source-layer"] as? JsonPrimitive)?.content.orEmpty()
        val paint = (layer["paint"] as? JsonObject).orEmpty()
        return when (type) {
            "line" -> {
                val major = "motorway" in id || "trunk" in id || "primary" in id || "major" in id
                val updated = paint + mapOf(
                    "line-color" to JsonPrimitive(if (major) "#FFF8E7" else "#FFFFFF"),
                    "line-opacity" to JsonPrimitive(if (major) 0.45 else 0.28),
                )
                JsonObject(layer + ("paint" to JsonObject(updated)))
            }
            "symbol" -> {
                if ("shield" in id || !hasText(layer)) return layer
                val isWater = "water" in sourceLayer
                val updated = paint + mapOf(
                    "text-color" to JsonPrimitive(if (isWater) "#B8DCFF" else "#FFFFFF"),
                    "text-halo-color" to JsonPrimitive(if (isWater) "rgba(8, 16, 28, 0.85)" else "rgba(10, 14, 20, 0.85)"),
                    "text-halo-width" to JsonPrimitive(1.5),
                    "text-halo-blur" to JsonPrimitive(0.5),
                )
                JsonObject(layer + ("paint" to JsonObject(updated)))
            }
            else -> layer
        }
    }

    /** Lifts contrast on OpenFreeMap's dark style so water, land, roads and labels read clearly. */
    private fun styleDarkStreets(layer: JsonObject): JsonObject {
        val id = (layer["id"] as? JsonPrimitive)?.content.orEmpty()
        val type = (layer["type"] as? JsonPrimitive)?.content
        val sourceLayer = (layer["source-layer"] as? JsonPrimitive)?.content.orEmpty()
        val paint = (layer["paint"] as? JsonObject).orEmpty()
        val overrides: Map<String, JsonElement> = when {
            type == "background" -> mapOf("background-color" to JsonPrimitive("#1A2029"))
            type == "fill" && sourceLayer == "water" -> mapOf("fill-color" to JsonPrimitive("#0D1E30"))
            type == "line" && sourceLayer == "waterway" -> mapOf("line-color" to JsonPrimitive("#16334D"))
            type == "fill" && ("park" in id || "wood" in id) -> mapOf("fill-color" to JsonPrimitive("#192922"))
            type == "fill" && sourceLayer == "building" -> mapOf(
                "fill-color" to JsonPrimitive("#232B36"),
                "fill-outline-color" to JsonPrimitive("#2C3542"),
            )
            type == "line" && sourceLayer == "transportation" -> when {
                "casing" in id -> mapOf("line-color" to JsonPrimitive("#12171F"))
                "motorway" in id -> mapOf("line-color" to JsonPrimitive("#5A6B82"))
                "major" in id || "trunk" in id || "primary" in id -> mapOf("line-color" to JsonPrimitive("#435063"))
                "minor" in id || "street" in id || "path" in id -> mapOf("line-color" to JsonPrimitive("#2E3846"))
                else -> emptyMap()
            }
            type == "symbol" && "shield" !in id && hasText(layer) -> if ("water" in sourceLayer) {
                mapOf(
                    "text-color" to JsonPrimitive("#7BA7CC"),
                    "text-halo-color" to JsonPrimitive("#0D1E30"),
                    "text-halo-width" to JsonPrimitive(1.2),
                )
            } else {
                mapOf(
                    "text-color" to JsonPrimitive("#CBD5E1"),
                    "text-halo-color" to JsonPrimitive("#141A22"),
                    "text-halo-width" to JsonPrimitive(1.2),
                )
            }
            else -> emptyMap()
        }
        return if (overrides.isEmpty()) layer else JsonObject(layer + ("paint" to JsonObject(paint + overrides)))
    }

    private fun hasText(layer: JsonObject): Boolean {
        val layout = layer["layout"] as? JsonObject
        val paint = layer["paint"] as? JsonObject
        return layout?.containsKey("text-field") == true || paint?.containsKey("text-color") == true
    }

    /** A provider layer worth keeping over the imagery: the names, and clean road centerlines. */
    private fun overImagery(layer: JsonObject): Boolean {
        val id = (layer["id"] as? JsonPrimitive)?.content.orEmpty()
        val type = (layer["type"] as? JsonPrimitive)?.content
        val sourceLayer = (layer["source-layer"] as? JsonPrimitive)?.content.orEmpty()
        if ("casing" in id || "rail" in id || "oneway" in id || "pier" in id) return false
        return type == "symbol" || (type == "line" && sourceLayer.startsWith("transportation"))
    }

    /** Casing behind the route: always dark over imagery so the bright ramp separates cleanly. */
    fun routeCasingColor(dark: Boolean, satellite: Boolean): String =
        if (dark || satellite) "#0B0F14" else "#FFFFFF"

    /** Zoom-scaled route casing width expression JSON (clean at z10 overview, bold at z18 replay). */
    fun routeCasingWidthJson(): String = routeCasingWidth().toString()

    /** Zoom-scaled route core width expression JSON. */
    fun routeLineWidthJson(): String = routeLineWidth().toString()

    private fun routeCasingWidth(): JsonArray = zoomWidth(6.0, 8.5, 11.0)

    private fun routeLineWidth(): JsonArray = zoomWidth(3.5, 5.0, 7.0)

    private fun zoomWidth(z10: Double, z14: Double, z18: Double): JsonArray = buildJsonArray {
        add("interpolate"); addJsonArray { add("linear") }; addJsonArray { add("zoom") }
        add(10); add(z10)
        add(14); add(z14)
        add(18); add(z18)
    }

    private fun addBaseLayers(
        sources: MutableMap<String, JsonElement>,
        layers: MutableList<JsonElement>,
        base: JsonObject?,
        dark: Boolean,
        imagery: SatelliteImagery?,
    ) {
        if (imagery != null) {
            layers += layer("background", "background", paint = obj("background-color" to JsonPrimitive(if (dark) "#15181C" else "#F2EFE9")))
            val rasterPaint = obj(
                "raster-saturation" to JsonPrimitive(-0.15),
                "raster-brightness-max" to JsonPrimitive(if (dark) 0.90 else 0.96),
                "raster-contrast" to JsonPrimitive(0.05),
            )
            if (imagery == SatelliteImagery.PNOA) {
                // EOX underneath catches manual zoom-out beyond Spain's outer bounds without asking IGN for purple tiles.
                sources[SATELLITE_FALLBACK] = buildJsonObject {
                    put("type", "raster")
                    putJsonArray("tiles") { add(JsonPrimitive(SatelliteImagery.EOX.tilesUrl)) }
                    put("tileSize", SatelliteImagery.EOX.tileSize)
                    put("maxzoom", SatelliteImagery.EOX.maxZoom)
                }
                layers += layer(SATELLITE_FALLBACK, "raster", source = SATELLITE_FALLBACK, paint = rasterPaint)
            }
            sources[SATELLITE] = buildJsonObject {
                put("type", "raster")
                putJsonArray("tiles") { add(JsonPrimitive(imagery.tilesUrl)) }
                put("tileSize", imagery.tileSize)
                put("maxzoom", imagery.maxZoom)
                if (imagery == SatelliteImagery.PNOA) {
                    putJsonArray("bounds") { SatelliteImagery.PNOA_BOUNDS.forEach { add(it) } }
                }
            }
            layers += layer(SATELLITE, "raster", source = SATELLITE, paint = rasterPaint)
            if (base != null) {
                sources[TERRAIN_DEM] = terrainDemSource()
                layers += satelliteHillshadeLayer()
                base["sources"]?.jsonObject?.let { sources.putAll(it) }
                base["layers"]?.jsonArray
                    ?.filter { overImagery(it.jsonObject) }
                    ?.map { styleOverImagery(it.jsonObject) }
                    ?.let { layers.addAll(it) }
            }
        } else if (base != null) {
            base["sources"]?.jsonObject?.let { sources.putAll(it) }
            sources[TERRAIN_DEM] = terrainDemSource()
            val baseLayers = base["layers"]?.jsonArray
            if (baseLayers != null) {
                val styled = baseLayers.map { raw ->
                    val obj = raw.jsonObject
                    if (dark) styleDarkStreets(obj) else obj
                }
                val hasBuilding3d = styled.any { (it["id"] as? JsonPrimitive)?.content == BUILDING_3D }
                var hillshadeAdded = false
                for (layerObj in styled) {
                    if (!hillshadeAdded && isAboveHillshade(layerObj)) {
                        layers += hillshadeLayer(dark)
                        hillshadeAdded = true
                    }
                    layers += layerObj
                    if (dark && !hasBuilding3d && (layerObj["id"] as? JsonPrimitive)?.content == "building") {
                        building3dLayer(layerObj)?.let { layers += it }
                    }
                }
                if (!hillshadeAdded) layers += hillshadeLayer(dark)
            }
        } else {
            layers += layer("background", "background", paint = obj("background-color" to JsonPrimitive(if (dark) "#15181C" else "#F2EFE9")))
        }
    }

    /**
     * [providerStyle] is the street map's style JSON: its sources, layers, fonts and icons stay and
     * the route is laid over them. Without it, or when it is not a style, the map is a plain
     * background with the route, and holds no URL at all. With [imagery] the satellite raster goes
     * at the bottom and, of the provider's layers, only the roads and the names stay over it.
     */
    fun build(scene: RideMapScene, dark: Boolean, providerStyle: String? = null, imagery: SatelliteImagery? = null): String {
        val base = parseBase(providerStyle)
        val sources = linkedMapOf<String, JsonElement>()
        val layers = mutableListOf<JsonElement>()
        addBaseLayers(sources, layers, base, dark, imagery)
        if (scene.previews.isNotEmpty()) {
            sources["previews"] = geojson(buildJsonObject {
                put("type", "FeatureCollection")
                putJsonArray("features") { scene.previews.forEach { add(lineFeature(it)) } }
            }, lineMetrics = false)
            // Halo and core: bright over streets and imagery alike.
            layers += layer("previews-halo", "line", source = "previews", paint = obj(
                "line-color" to JsonPrimitive(routeCasingColor(dark, imagery != null)),
                "line-width" to JsonPrimitive(6),
                "line-opacity" to JsonPrimitive(0.6),
            ))
            layers += layer("previews", "line", source = "previews", paint = obj(
                "line-color" to JsonPrimitive(if (dark || imagery != null) "#82B1FF" else "#2979FF"),
                "line-width" to JsonPrimitive(3),
                "line-opacity" to JsonPrimitive(0.95),
            ))
        }
        val casingColor = routeCasingColor(dark, imagery != null)
        scene.lines.forEachIndexed { i, segment ->
            val id = "route-$i"
            sources[id] = geojson(lineFeature(segment.points), lineMetrics = true)
            layers += layer("$id-casing", "line", source = id, paint = obj(
                "line-color" to JsonPrimitive(casingColor),
                "line-width" to routeCasingWidth(),
            ), layout = round())
            layers += layer(id, "line", source = id, paint = obj(
                "line-width" to routeLineWidth(),
                "line-gradient" to gradient(segment.points, segment.ramp),
            ), layout = round())
        }
        sources["markers"] = geojson(markerFeatures(scene), lineMetrics = false)
        layers += markerLayers()
        return buildJsonObject {
            base?.forEach { (key, value) -> if (key != "sources" && key != "layers") put(key, value) }
            put("version", 8)
            putJsonObject("sources") { sources.forEach { (k, v) -> put(k, v) } }
            putJsonArray("layers") { layers.forEach { add(it) } }
        }.toString()
    }

    /**
     * Base map style alone (streets or satellite, plus empty previews and markers layers) so a
     * warmed MapView can load the heavy provider style once and swap ride geometry dynamically.
     */
    fun baseStyle(dark: Boolean, providerStyle: String? = null, imagery: SatelliteImagery? = null): String {
        val base = parseBase(providerStyle)
        val sources = linkedMapOf<String, JsonElement>()
        val layers = mutableListOf<JsonElement>()
        addBaseLayers(sources, layers, base, dark, imagery)
        sources["previews"] = geojson(previewsFeatureCollection(emptyList()), lineMetrics = false)
        layers += layer("previews-halo", "line", source = "previews", paint = obj(
            "line-color" to JsonPrimitive(routeCasingColor(dark, imagery != null)),
            "line-width" to JsonPrimitive(6),
            "line-opacity" to JsonPrimitive(0.6),
        ))
        layers += layer("previews", "line", source = "previews", paint = obj(
            "line-color" to JsonPrimitive(if (dark || imagery != null) "#82B1FF" else "#2979FF"),
            "line-width" to JsonPrimitive(3),
            "line-opacity" to JsonPrimitive(0.95),
        ))
        sources["markers"] = geojson(markerFeatures(RideMapScene()), lineMetrics = false)
        layers += markerLayers()
        return buildJsonObject {
            base?.forEach { (key, value) -> if (key != "sources" && key != "layers") put(key, value) }
            put("version", 8)
            putJsonObject("sources") { sources.forEach { (k, v) -> put(k, v) } }
            putJsonArray("layers") { layers.forEach { add(it) } }
        }.toString()
    }

    /** Preview lines GeoJSON for dynamic updates on a warmed style. */
    fun previewsGeoJson(previews: List<List<LatLon>>): String = previewsFeatureCollection(previews).toString()

    /** Single segment LineString GeoJSON for dynamic route layer updates. */
    fun segmentGeoJson(points: List<LatLon>): String = lineFeature(points).toString()

    /** MapLibre line-gradient expression JSON for a segment's ramp. */
    fun segmentGradientJson(points: List<LatLon>, ramp: List<Float>): String = gradient(points, ramp).toString()

    /** The style image a marker of [kind] is drawn with; none for the cursor, which is a circle. */
    fun markerImageId(kind: SceneMarkerKind): String? = if (kind == SceneMarkerKind.CURSOR) null else "$MARKER_IMAGE${kind.name}"

    /** The markers alone, so the chart cursor can move without reloading the style. */
    fun markers(scene: RideMapScene): String = markerFeatures(scene).toString()

    /** MapLibre style image id for a point-anchored annotation pill. */
    fun annotationImageId(id: String): String = "ann-$id"

    /** Point GeoJSON for a set of map annotations, each referencing its registered pill bitmap. */
    fun annotationsGeoJson(annotations: List<SceneAnnotation>): String = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") {
            annotations.forEach { annotation ->
                addJsonObject {
                    put("type", "Feature")
                    putJsonObject("properties") {
                        put("id", annotation.id)
                        put("icon", annotationImageId(annotation.id))
                        put("lat", annotation.position.latitude)
                        put("lon", annotation.position.longitude)
                    }
                    putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(annotation.position.longitude); add(annotation.position.latitude) }
                    }
                }
            }
        }
    }.toString()

    private fun previewsFeatureCollection(previews: List<List<LatLon>>) = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") { previews.forEach { add(lineFeature(it)) } }
    }

    private fun markerFeatures(scene: RideMapScene) = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") {
            scene.markers.forEach { marker ->
                addJsonObject {
                    put("type", "Feature")
                    putJsonObject("properties") { put("kind", marker.kind.name) }
                    putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(marker.position.longitude); add(marker.position.latitude) }
                    }
                }
            }
        }
    }

    fun hex(argb: Long): String = "#%06X".format(argb and 0xFFFFFF)

    /** Colours by distance along the line: line-gradient only knows line-progress. */
    private fun gradient(points: List<LatLon>, ramp: List<Float>): JsonArray {
        val cumulative = DoubleArray(points.size)
        for (i in 1 until points.size) cumulative[i] = cumulative[i - 1] + GeoMath.haversineMeters(points[i - 1], points[i])
        val total = cumulative.last().takeIf { it > 0 } ?: 1.0
        val step = maxOf(1, points.size / MAX_STOPS)
        val indices = (points.indices step step).toMutableList().apply { if (last() != points.lastIndex) add(points.lastIndex) }
        var lastProgress = -1.0
        return buildJsonArray {
            add("interpolate"); addJsonArray { add("linear") }; addJsonArray { add("line-progress") }
            for (i in indices) {
                val progress = cumulative[i] / total
                if (progress <= lastProgress) continue
                lastProgress = progress
                add(progress); add(hex(RideRamp.colorAt(ramp.getOrElse(i) { 0f })))
            }
            if (lastProgress < 0) { add(0.0); add(hex(RideRamp.colorAt(0f))) }
        }
    }

    private fun lineFeature(points: List<LatLon>) = buildJsonObject {
        put("type", "Feature")
        putJsonObject("properties") {}
        putJsonObject("geometry") {
            put("type", "LineString")
            putJsonArray("coordinates") { points.forEach { p -> addJsonArray { add(p.longitude); add(p.latitude) } } }
        }
    }

    private fun geojson(data: JsonObject, lineMetrics: Boolean) = buildJsonObject {
        put("type", "geojson")
        if (lineMetrics) put("lineMetrics", true)
        put("data", data)
    }

    /** Start, end and stops as icons over the route; the cursor, a circle over them. */
    private fun markerLayers(): List<JsonObject> {
        val kind = buildJsonArray { add("get"); add("kind") }
        return listOf(
            layer(
                MARKER_ICONS_LAYER, "symbol", source = "markers",
                layout = obj(
                    "icon-image" to buildJsonArray { add("concat"); add(MARKER_IMAGE); add(kind) },
                    "icon-allow-overlap" to JsonPrimitive(true),
                    "icon-ignore-placement" to JsonPrimitive(true),
                ),
                filter = buildJsonArray { add("!="); add(kind); add(SceneMarkerKind.CURSOR.name) },
            ),
            layer(
                "markers", "circle", source = "markers",
                paint = obj(
                    "circle-radius" to JsonPrimitive(7),
                    "circle-stroke-width" to JsonPrimitive(3),
                    "circle-stroke-color" to JsonPrimitive("#FFFFFF"),
                    "circle-color" to JsonPrimitive("#2979FF"),
                ),
                filter = buildJsonArray { add("=="); add(kind); add(SceneMarkerKind.CURSOR.name) },
            ),
        )
    }

    private fun isAboveHillshade(layer: JsonObject): Boolean {
        val type = (layer["type"] as? JsonPrimitive)?.content
        val sourceLayer = (layer["source-layer"] as? JsonPrimitive)?.content.orEmpty()
        return type == "symbol" ||
            type == "line" ||
            sourceLayer == "building" ||
            sourceLayer == "aeroway" ||
            sourceLayer.startsWith("transportation")
    }

    private fun terrainDemSource(): JsonObject = buildJsonObject {
        put("type", "raster-dem")
        putJsonArray("tiles") { add(JsonPrimitive(StreetMap.TERRAIN_DEM_TILES)) }
        put("encoding", "terrarium")
        put("tileSize", 256)
        put("maxzoom", StreetMap.TERRAIN_DEM_MAX_ZOOM)
    }

    private fun satelliteHillshadeLayer(): JsonObject = layer(
        HILLSHADE,
        "hillshade",
        source = TERRAIN_DEM,
        paint = obj(
            "hillshade-exaggeration" to JsonPrimitive(0.22),
            "hillshade-shadow-color" to JsonPrimitive("#000000"),
            "hillshade-highlight-color" to JsonPrimitive("#FFFFFF"),
            "hillshade-accent-color" to JsonPrimitive("#000000"),
            "hillshade-illumination-direction" to JsonPrimitive(315),
        ),
    )

    private fun hillshadeLayer(dark: Boolean): JsonObject = layer(
        HILLSHADE,
        "hillshade",
        source = TERRAIN_DEM,
        paint = if (dark) {
            obj(
                "hillshade-exaggeration" to JsonPrimitive(0.55),
                "hillshade-shadow-color" to JsonPrimitive("#05080D"),
                "hillshade-highlight-color" to JsonPrimitive("#6E84A3"),
                "hillshade-accent-color" to JsonPrimitive("#0B121D"),
                "hillshade-illumination-direction" to JsonPrimitive(315),
            )
        } else {
            obj(
                "hillshade-exaggeration" to JsonPrimitive(0.35),
                "hillshade-shadow-color" to JsonPrimitive("#475569"),
                "hillshade-highlight-color" to JsonPrimitive("#FFFFFF"),
                "hillshade-accent-color" to JsonPrimitive("#64748B"),
                "hillshade-illumination-direction" to JsonPrimitive(315),
            )
        },
    )

    private fun building3dLayer(buildingLayer: JsonObject): JsonObject? {
        val source = (buildingLayer["source"] as? JsonPrimitive)?.content ?: return null
        val sourceLayer = (buildingLayer["source-layer"] as? JsonPrimitive)?.content ?: return null
        return buildJsonObject {
            put("id", BUILDING_3D)
            put("type", "fill-extrusion")
            put("source", source)
            put("source-layer", sourceLayer)
            put("minzoom", 14)
            putJsonObject("paint") {
                put("fill-extrusion-color", "#2B3442")
                put("fill-extrusion-opacity", 0.78)
                put("fill-extrusion-height", buildJsonArray { add("get"); add("render_height") })
                put("fill-extrusion-base", buildJsonArray { add("get"); add("render_min_height") })
            }
        }
    }

    private fun round() = obj("line-cap" to JsonPrimitive("round"), "line-join" to JsonPrimitive("round"))

    private fun obj(vararg entries: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(entries.toMap())

    private fun layer(
        id: String,
        type: String,
        source: String? = null,
        paint: JsonObject? = null,
        layout: JsonObject? = null,
        filter: JsonArray? = null,
    ) = buildJsonObject {
        put("id", id); put("type", type)
        source?.let { put("source", it) }
        filter?.let { put("filter", it) }
        layout?.let { put("layout", it) }
        paint?.let { put("paint", it) }
    }
}
