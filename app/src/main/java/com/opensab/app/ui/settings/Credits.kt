package com.opensab.app.ui.settings

/** One thing OpenSAB uses and has to credit: who made it, what it says, under which licence. */
data class Credit(val name: String, val notice: String, val licence: String, val url: String)

/** A project whose ideas helped and none of whose code is used, so it has no licence to show. */
data class Thanks(val name: String, val reason: Int, val url: String)

/** A heading of the licences sheet and what goes under it. */
data class CreditGroup(val title: Int, val credits: List<Credit>)

/**
 * Everything OpenSAB credits, in one place: the map data and imagery, the weather, and the open
 * source libraries in the APK. A map folds its own line behind an (i); here it is all whole.
 */
object Credits {

    val thanks: List<Thanks> = listOf(
        Thanks("Gadgetbridge", com.opensab.app.R.string.settings_credits_gadgetbridge, "https://codeberg.org/Freeyourgadget/Gadgetbridge"),
    )

    val groups: List<CreditGroup> = listOf(
        CreditGroup(
            com.opensab.app.R.string.settings_credits_maps,
            listOf(
                Credit("OpenStreetMap", "© OpenStreetMap contributors", "ODbL 1.0", "https://www.openstreetmap.org/copyright"),
                Credit("OpenMapTiles", "© OpenMapTiles", "CC BY 4.0", "https://openmaptiles.org"),
                Credit("OpenFreeMap", "© OpenFreeMap", "MIT", "https://openfreemap.org"),
                Credit(
                    "EOxCloudless 2025 (EOX)",
                    "EOxCloudless 2025 by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2025)",
                    "CC BY-NC-SA 4.0",
                    "https://cloudless.eox.at",
                ),
                Credit(
                    "PNOA (IGN)",
                    "Ortoimagen PNOA cedida por © Instituto Geográfico Nacional de España",
                    "CC BY 4.0",
                    "https://pnoa.ign.es",
                ),
                Credit(
                    "Terrain Tiles (Mapzen / AWS Open Data)",
                    "Elevation tiles from AWS Open Data (SRTM, USGS, EU-DEM)",
                    "Public Domain / CC BY",
                    "https://registry.opendata.aws/terrain-tiles/",
                ),
            ),
        ),
        CreditGroup(
            com.opensab.app.R.string.settings_credits_weather,
            listOf(Credit("Open-Meteo", "Weather data by Open-Meteo.com", "CC BY 4.0", "https://open-meteo.com")),
        ),
        CreditGroup(
            com.opensab.app.R.string.settings_credits_libraries,
            listOf(
                Credit("MapLibre Native", "© MapLibre contributors", "BSD 2-Clause", "https://github.com/maplibre/maplibre-native"),
                Credit("LiteRT-LM", "© Google", "Apache 2.0", "https://github.com/google-ai-edge/LiteRT-LM"),
                Credit("Qwen 2.5 0.5B Instruct (base of OpenSAB Assist)", "© Qwen Team, Alibaba Cloud", "Apache 2.0", "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct"),
                Credit("Android Jetpack (Compose, Navigation, Lifecycle, DataStore, Media)", "© The Android Open Source Project", "Apache 2.0", "https://developer.android.com/jetpack"),
                Credit("Material Components and Material Icons", "© Google", "Apache 2.0", "https://m3.material.io"),
                Credit("Kotlin, kotlinx.coroutines and kotlinx.serialization", "© JetBrains", "Apache 2.0", "https://kotlinlang.org"),
                Credit("Dagger Hilt", "© The Dagger Authors", "Apache 2.0", "https://dagger.dev/hilt"),
                Credit("OkHttp", "© Square, Inc.", "Apache 2.0", "https://square.github.io/okhttp"),
                Credit("Timber", "© Jake Wharton", "Apache 2.0", "https://github.com/JakeWharton/timber"),
            ),
        ),
    )
}
