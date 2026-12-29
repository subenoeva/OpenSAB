package com.opensab.app.ui.rides.map.maplibre

import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMapScene
import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.app.ui.rides.map.RideRamp
import com.opensab.app.ui.rides.map.SatelliteImagery
import com.opensab.app.ui.rides.map.SceneMarkerKind
import com.opensab.app.ui.rides.map.SceneSegment
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleFactoryTest {

    private val t0 = 1_781_429_400_000L
    private val g1 = listOf(
        Fix(t0, 42.5000, -8.8000, speedMps = 10.0),
        Fix(t0 + 60_000, 42.5090, -8.8000, speedMps = 20.0),
        Fix(t0 + 120_000, 42.5090, -8.7878, speedMps = 30.0),
        Fix(t0 + 180_000, 42.5180, -8.7878, speedMps = 15.0),
    )
    private val scene: RideMapScene = RideMapScenes.detail(
        LoadedRide(
            RideDocument("r", segmentIds = listOf("s")),
            listOf(LoadedSegment(SegmentDocument("s", startMillis = t0, endMillis = t0, closeKind = CloseKind.SESSION_CLOSED), g1, emptyList())),
        ),
        RideColoring.SPEED,
        cursor = null,
        stops = emptyList(),
    )
    private val provider = """{"version":8,"glyphs":"https://tiles.example.org/fonts/{fontstack}/{range}.pbf",""" +
        """"sprite":"https://tiles.example.org/sprites/ofm",""" +
        """"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.example.org/planet"}},""" +
        """"layers":[{"id":"land","type":"background"},{"id":"roads","type":"line","source":"openmaptiles","source-layer":"transportation"}]}"""

    private fun style(json: String) = Json.parseToJsonElement(json).jsonObject
    private fun layers(json: String) = style(json)["layers"]!!.jsonArray.map { it.jsonObject }
    private fun layerIds(json: String) = layers(json).map { it["id"]!!.jsonPrimitive.content }

    @Test
    fun goldenVectorG13WithoutTheProvidersStyleThereIsNoNetworkAnywhere() {
        val json = MapStyleFactory.build(scene, dark = false)

        assertEquals(listOf("background", "route-0-casing", "route-0", "marker-icons", "markers"), layerIds(json))
        assertFalse(json.contains("http"))
        assertFalse(style(json).containsKey("glyphs"))
        assertFalse(style(json).containsKey("sprite"))
    }

    /** Numbered after leaving the single fixes out, so the live map finds no layer without a route. */
    @Test
    fun onlyPiecesWithALineGetALayer() {
        fun segment(points: Int) = SceneSegment(g1.take(points).map { it.position }, List(points) { 0.5f })
        val json = MapStyleFactory.build(RideMapScene(segments = listOf(segment(1), segment(2), segment(1), segment(3))), dark = false)

        assertEquals(setOf("route-0", "route-1"), style(json)["sources"]!!.jsonObject.keys.filter { it.startsWith("route-") }.toSet())
        assertEquals(listOf("route-0-casing", "route-0", "route-1-casing", "route-1"), layerIds(json).filter { it.startsWith("route-") })
    }

    @Test
    fun theRouteIsAGeoJsonSourceWithLineMetricsAndAGradientBetweenTheRampEnds() {
        val json = MapStyleFactory.build(scene, dark = false)
        val source = style(json)["sources"]!!.jsonObject["route-0"]!!.jsonObject
        val gradient = layers(json).single { it["id"]!!.jsonPrimitive.content == "route-0" }["paint"]!!.jsonObject["line-gradient"]!!.jsonArray

        assertEquals("geojson", source["type"]!!.jsonPrimitive.content)
        assertTrue(source["lineMetrics"]!!.jsonPrimitive.boolean)
        assertEquals("line-progress", gradient[2].jsonArray[0].jsonPrimitive.content)
        val colors = gradient.drop(3).chunked(2).map { it[1].jsonPrimitive.content }
        assertEquals(MapStyleFactory.hex(RideRamp.colorAt(0f)), colors.first())
        assertTrue(MapStyleFactory.hex(RideRamp.colorAt(1f)) in colors)
    }

    private val richProvider = """{"version":8,"glyphs":"https://tiles.example.org/fonts/{fontstack}/{range}.pbf",""" +
        """"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.example.org/planet"}},""" +
        """"layers":[{"id":"land","type":"background"},""" +
        """{"id":"water","type":"fill","source":"openmaptiles","source-layer":"water"},""" +
        """{"id":"river","type":"line","source":"openmaptiles","source-layer":"waterway"},""" +
        """{"id":"roads","type":"line","source":"openmaptiles","source-layer":"transportation"},""" +
        """{"id":"names","type":"symbol","source":"openmaptiles","source-layer":"place"}]}"""

    @Test
    fun startEndAndStopsAreIconsOverTheRouteAndTheCursorACircleOverThem() {
        val json = MapStyleFactory.build(scene, dark = false, providerStyle = provider)
        val (icons, cursor) = layers(json).takeLast(2)

        assertEquals("marker-icons", icons["id"]!!.jsonPrimitive.content)
        assertEquals("symbol", icons["type"]!!.jsonPrimitive.content)
        assertEquals("markers", cursor["id"]!!.jsonPrimitive.content)
        assertEquals("circle", cursor["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun theIconLayerDrawsEveryMarkerButTheCursorWithTheImageOfItsKind() {
        val icons = layers(MapStyleFactory.build(scene, dark = false)).single { it["id"]!!.jsonPrimitive.content == "marker-icons" }

        assertEquals("""["!=",["get","kind"],"CURSOR"]""", icons["filter"].toString())
        assertEquals("""["concat","marker-",["get","kind"]]""", icons["layout"]!!.jsonObject["icon-image"].toString())
        assertTrue(icons["layout"]!!.jsonObject["icon-allow-overlap"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun theCircleLayerDrawsTheCursorAlone() {
        val cursor = layers(MapStyleFactory.build(scene, dark = true)).single { it["id"]!!.jsonPrimitive.content == "markers" }

        assertEquals("""["==",["get","kind"],"CURSOR"]""", cursor["filter"].toString())
    }

    @Test
    fun eachMarkerKindButTheCursorHasAnImageOfItsOwn() {
        val ids = SceneMarkerKind.entries.mapNotNull(MapStyleFactory::markerImageId)

        assertEquals(listOf("marker-START", "marker-END", "marker-STOP", "marker-BOOKMARK"), ids)
    }

    @Test
    fun theDarkThemeChangesTheBackgroundAndNotTheRoute() {
        val light = MapStyleFactory.build(scene, dark = false)
        val dark = MapStyleFactory.build(scene, dark = true)
        fun paint(json: String, id: String) = layers(json).single { it["id"]!!.jsonPrimitive.content == id }["paint"]

        assertNotEquals(paint(light, "background"), paint(dark, "background"))
        assertEquals(paint(light, "route-0"), paint(dark, "route-0"))
    }

    @Test
    fun theRouteIsLaidOverTheProvidersStyleWhichKeepsItsLayersGlyphsAndSprite() {
        val json = MapStyleFactory.build(scene, dark = false, providerStyle = provider)

        assertEquals(listOf("land", "hillshade", "roads", "route-0-casing", "route-0", "marker-icons", "markers"), layerIds(json))
        assertTrue(style(json)["sources"]!!.jsonObject.containsKey("openmaptiles"))
        assertEquals("https://tiles.example.org/fonts/{fontstack}/{range}.pbf", style(json)["glyphs"]!!.jsonPrimitive.content)
        assertEquals("https://tiles.example.org/sprites/ofm", style(json)["sprite"]!!.jsonPrimitive.content)
    }

    @Test
    fun aProviderAnswerThatIsNotAStyleFallsBackToBackgroundAndRoute() {
        val json = MapStyleFactory.build(scene, dark = false, providerStyle = "<html>503</html>")

        assertEquals(listOf("background", "route-0-casing", "route-0", "marker-icons", "markers"), layerIds(json))
    }

    @Test
    fun aSceneOfPreviewsDrawsEachOneUncoloured() {
        val all = RideMapScene(previews = listOf(g1.map { it.position }, g1.map { it.position }))

        // A dark halo under each trace keeps it bright over streets and imagery alike.
        assertEquals(listOf("background", "previews-halo", "previews", "marker-icons", "markers"), layerIds(MapStyleFactory.build(all, dark = false)))
    }

    @Test
    fun baseStyleIncludesEmptyPreviewsAndMarkersForDynamicUpdates() {
        val json = MapStyleFactory.baseStyle(dark = true, providerStyle = provider, imagery = null)
        assertEquals(listOf("land", "hillshade", "roads", "previews-halo", "previews", "marker-icons", "markers"), layerIds(json))
        assertTrue(MapStyleFactory.previewsGeoJson(listOf(g1.map { it.position })).contains("LineString"))
        assertTrue(MapStyleFactory.segmentGeoJson(g1.map { it.position }).contains("LineString"))
        assertTrue(MapStyleFactory.segmentGradientJson(g1.map { it.position }, listOf(0f, 0.5f, 1f, 0.2f)).contains("line-progress"))
    }

    @Test
    fun aSegmentOfOnePointStillHasAValidGradient() {
        val gradient = Json.parseToJsonElement(MapStyleFactory.segmentGradientJson(listOf(LatLon(42.5, -8.8)), listOf(0f))).jsonArray

        assertTrue(gradient.size >= 5)
    }

    @Test
    fun satelliteWithoutTheProvidersStyleIsTheImageryAndTheRoute() {
        val json = MapStyleFactory.build(scene, dark = false, imagery = SatelliteImagery.EOX)

        // The theme background shows while tiles load or when they cannot.
        assertEquals(listOf("background", "satellite", "route-0-casing", "route-0", "marker-icons", "markers"), layerIds(json))
        val source = style(json)["sources"]!!.jsonObject["satellite"]!!.jsonObject
        assertEquals("raster", source["type"]!!.jsonPrimitive.content)
        assertEquals(
            "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2025_3857/default/g/{z}/{y}/{x}.jpg",
            source["tiles"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertEquals(128, source["tileSize"]!!.jsonPrimitive.content.toInt())
        assertEquals(14, source["maxzoom"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun pnoaSatelliteUsesIgnOrthoTilesAtZoom19AndHiDpiTileSize() {
        val json = MapStyleFactory.baseStyle(dark = false, providerStyle = richProvider, imagery = SatelliteImagery.PNOA)
        val sources = style(json)["sources"]!!.jsonObject
        val source = sources["satellite"]!!.jsonObject

        assertEquals("raster", source["type"]!!.jsonPrimitive.content)
        assertEquals(SatelliteImagery.PNOA.tilesUrl, source["tiles"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(128, source["tileSize"]!!.jsonPrimitive.content.toInt())
        assertEquals(19, source["maxzoom"]!!.jsonPrimitive.content.toInt())
        assertEquals(4, source["bounds"]!!.jsonArray.size)
        assertEquals(SatelliteImagery.EOX.tilesUrl, sources["satellite-fallback"]!!.jsonObject["tiles"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(layerIds(json).contains("hillshade"))
    }

    /** Over the imagery only the roads and the names stay: fills would hide it. */
    @Test
    fun satelliteKeepsTheProvidersRoadsAndLabelsAndDropsItsFills() {
        val json = MapStyleFactory.build(scene, dark = false, providerStyle = richProvider, imagery = SatelliteImagery.EOX)

        assertEquals(listOf("background", "satellite", "hillshade", "roads", "names", "route-0-casing", "route-0", "marker-icons", "markers"), layerIds(json))
        assertEquals("https://tiles.example.org/fonts/{fontstack}/{range}.pbf", style(json)["glyphs"]!!.jsonPrimitive.content)
    }

    @Test
    fun satelliteDropsCasingsAndRailwaysAndStylesRoadsAndLabelsForPhotoContrast() {
        val hybridProvider = """{"version":8,"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.example.org/planet"}},""" +
            """"layers":[""" +
            """{"id":"highway_motorway_casing","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#000000"}},""" +
            """{"id":"highway_motorway_inner","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#111111"}},""" +
            """{"id":"highway_minor","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#222222"}},""" +
            """{"id":"railway","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#333333"}},""" +
            """{"id":"water_name","type":"symbol","source":"openmaptiles","source-layer":"water_name","layout":{"text-field":"{name}"},"paint":{"text-color":"#222222"}},""" +
            """{"id":"place_city","type":"symbol","source":"openmaptiles","source-layer":"place","layout":{"text-field":"{name}"},"paint":{"text-color":"#222222"}}]}"""

        val json = MapStyleFactory.baseStyle(dark = true, providerStyle = hybridProvider, imagery = SatelliteImagery.PNOA)
        val ids = layerIds(json)
        assertFalse(ids.contains("highway_motorway_casing"))
        assertFalse(ids.contains("railway"))

        val byId = layers(json).associateBy { it["id"]!!.jsonPrimitive.content }
        val rasterPaint = byId["satellite"]!!["paint"]!!.jsonObject
        assertTrue(rasterPaint["raster-saturation"]!!.jsonPrimitive.content.toDouble() < 0.0)
        assertTrue(rasterPaint["raster-brightness-max"]!!.jsonPrimitive.content.toDouble() < 1.0)

        assertEquals("#FFF8E7", byId["highway_motorway_inner"]!!["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#FFFFFF", byId["highway_minor"]!!["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#B8DCFF", byId["water_name"]!!["paint"]!!.jsonObject["text-color"]!!.jsonPrimitive.content)
        assertEquals("#FFFFFF", byId["place_city"]!!["paint"]!!.jsonObject["text-color"]!!.jsonPrimitive.content)
        assertTrue(byId["place_city"]!!["paint"]!!.jsonObject["text-halo-width"]!!.jsonPrimitive.content.toDouble() >= 1.5)
    }

    @Test
    fun darkStreetsRethemesWaterLandRoadsAndLabelsForReadability() {
        val darkProvider = """{"version":8,"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.example.org/planet"}},""" +
            """"layers":[""" +
            """{"id":"background","type":"background","paint":{"background-color":"#0e0e0e"}},""" +
            """{"id":"water","type":"fill","source":"openmaptiles","source-layer":"water","paint":{"fill-color":"#090909"}},""" +
            """{"id":"highway_motorway_inner","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#1a1a1a"}},""" +
            """{"id":"place_city","type":"symbol","source":"openmaptiles","source-layer":"place","layout":{"text-field":"{name}"},"paint":{"text-color":"#666666"}}]}"""

        val json = MapStyleFactory.baseStyle(dark = true, providerStyle = darkProvider, imagery = null)
        val byId = layers(json).associateBy { it["id"]!!.jsonPrimitive.content }

        assertEquals("#1A2029", byId["background"]!!["paint"]!!.jsonObject["background-color"]!!.jsonPrimitive.content)
        assertEquals("#0D1E30", byId["water"]!!["paint"]!!.jsonObject["fill-color"]!!.jsonPrimitive.content)
        assertEquals("#5A6B82", byId["highway_motorway_inner"]!!["paint"]!!.jsonObject["line-color"]!!.jsonPrimitive.content)
        assertEquals("#CBD5E1", byId["place_city"]!!["paint"]!!.jsonObject["text-color"]!!.jsonPrimitive.content)
    }

    @Test
    fun routeUsesZoomScaledWidthAndDarkCasingOverSatelliteEvenInLightTheme() {
        val json = MapStyleFactory.build(scene, dark = false, imagery = SatelliteImagery.PNOA)
        val byId = layers(json).associateBy { it["id"]!!.jsonPrimitive.content }
        val casingPaint = byId["route-0-casing"]!!["paint"]!!.jsonObject
        val routePaint = byId["route-0"]!!["paint"]!!.jsonObject

        assertEquals("#0B0F14", casingPaint["line-color"]!!.jsonPrimitive.content)
        assertEquals("interpolate", casingPaint["line-width"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("interpolate", routePaint["line-width"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("#FFFFFF", MapStyleFactory.routeCasingColor(dark = false, satellite = false))
        assertEquals("#0B0F14", MapStyleFactory.routeCasingColor(dark = false, satellite = true))
    }

    @Test
    fun streetsAddTerrariumHillshadeBelowRoadsAnd3dBuildingsInDarkTheme() {
        val darkWithBuildings = """{"version":8,"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.example.org/planet"}},""" +
            """"layers":[""" +
            """{"id":"background","type":"background","paint":{"background-color":"#0e0e0e"}},""" +
            """{"id":"water","type":"fill","source":"openmaptiles","source-layer":"water","paint":{"fill-color":"#090909"}},""" +
            """{"id":"building","type":"fill","source":"openmaptiles","source-layer":"building","minzoom":12,"paint":{"fill-color":"#111111"}},""" +
            """{"id":"highway_minor","type":"line","source":"openmaptiles","source-layer":"transportation","paint":{"line-color":"#222222"}}]}"""

        val json = MapStyleFactory.baseStyle(dark = true, providerStyle = darkWithBuildings, imagery = null)
        val dem = style(json)["sources"]!!.jsonObject["terrain-dem"]!!.jsonObject
        assertEquals("raster-dem", dem["type"]!!.jsonPrimitive.content)
        assertEquals("terrarium", dem["encoding"]!!.jsonPrimitive.content)
        assertEquals(15, dem["maxzoom"]!!.jsonPrimitive.content.toInt())

        val ids = layerIds(json)
        assertTrue(ids.indexOf("hillshade") in (ids.indexOf("water") + 1) until ids.indexOf("highway_minor"))
        assertTrue(ids.contains("building-3d"))
        assertEquals(ids.indexOf("building") + 1, ids.indexOf("building-3d"))

        val b3d = layers(json).single { it["id"]!!.jsonPrimitive.content == "building-3d" }
        assertEquals("fill-extrusion", b3d["type"]!!.jsonPrimitive.content)
        assertEquals(14, b3d["minzoom"]!!.jsonPrimitive.content.toInt())
        assertEquals("""["get","render_height"]""", b3d["paint"]!!.jsonObject["fill-extrusion-height"].toString())
    }
}
