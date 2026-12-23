package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.DisplayEncoder
import com.opensab.sab.protocol.projection.DisplayText
import com.opensab.sab.protocol.projection.DisplaySymbol
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.normalizeText

enum class DemoFeature(val label: String) {
    WEATHER("Wetter"), NAVIGATION("Navigation"), MUSIC("Musik"), VOLUME("Lautstärke"),
    GARAGE("Garage · Test"), SOS_TEST("SOS-Test")
}

data class DemoSample(val title: String, val detail: String, val speech: String)

/** Immutable data for the phone, published together with the corresponding frame receipt. */
class CockpitSnapshot internal constructor(
    val feature: DemoFeature,
    val opened: Boolean,
    val index: Int,
    val count: Int,
    val title: String,
    val detail: String,
    val volume: Int,
    val playing: Boolean,
    val announcement: String?,
    val garageConfirming: Boolean,
    val garageCount: Int,
    val garageTarget: String?,
    val icon: Int
) {
    val header: String get() = if (opened) feature.label else "Hauptmenü"

    internal fun withoutSpeech() = if (announcement == null) this else
        CockpitSnapshot(feature, opened, index, count, title, detail, volume, playing, null,
            garageConfirming, garageCount, garageTarget, icon)

    internal fun encode(id: Int, background: Int): ByteArray {
        val heading = DisplayText(header, 0)
        val first = DisplayText(title, 0)
        val second = DisplayText(detail, 0)
        val content = icon.takeIf { it != 0 }?.let { DisplaySymbol(it, 0) }
        return if (opened) {
            DisplayEncoder.live(id, background, heading, 1, null, null, 1, content, first, second)
        } else {
            DisplayEncoder.menu(id, background, heading, 1,
                if (count > 1) DisplaySymbol(IconId.MENU_ARROW_UP.id, 0) else null,
                if (count > 1) DisplaySymbol(IconId.MENU_ARROW_DOWN.id, 0) else null,
                null, DisplaySymbol(IconId.MENU_ARROW_RIGHT.id, 0), content, first, second)
        }
    }
}

private val forecast = listOf(
    DemoSample("19 °C", "Jetzt · Leicht bewölkt", "Jetzt 19 Grad und leicht bewölkt."),
    DemoSample("21 °C", "In 1 Stunde · Sonnig", "In einer Stunde sonnig bei 21 Grad."),
    DemoSample("17 °C", "In 2 Stunden · Regen", "In zwei Stunden Regen bei 17 Grad.")
)
private val turns = listOf(
    DemoSample("350 m", "Rechts · Seestraße", "In 350 Metern rechts in die Seestraße abbiegen."),
    DemoSample("1,2 km", "Links · Am Hafen", "In 1,2 Kilometern links in die Straße Am Hafen abbiegen."),
    DemoSample("Ziel erreicht", "Hafenplatz", "Du hast den Hafenplatz erreicht.")
)
private val tracks = listOf("Küstenstraße", "Fernlicht", "Bergpass")

private fun String.displayLine() =
    ProjectionBuffer.truncateUtf8(normalizeText(this), ProjectionBuffer.MAX_TEXT_BYTES).decodeToString()

private data class Cursor(
    val feature: DemoFeature = DemoFeature.WEATHER,
    val opened: Boolean = false,
    val weatherIndex: Int = 0,
    val turnIndex: Int = 0,
    val garageIndex: Int = 0,
    val track: Int = 0,
    val playing: Boolean = false,
    val volume: Int = 5,
    val restoreVolume: Int = 5
)

/** Simulation-only model. Phone samples are values, never hardware or media callbacks. */
internal class DemoCockpit {
    private var menu = listOf(DemoFeature.WEATHER, DemoFeature.NAVIGATION, DemoFeature.MUSIC, DemoFeature.VOLUME)
    private var weather = forecast
    private var navigation = turns
    private var cursor = Cursor()
    private var submitted: Cursor? = null
    private var accepted: Cursor? = null
    private var announce = false
    val garage = DemoGarage()
    val sos = DemoSos()
    val showsSos get() = cursor.feature == DemoFeature.SOS_TEST

    fun configure(items: List<DemoFeature>, readings: List<DemoSample>, maneuvers: List<DemoSample>): Boolean {
        val order = items.distinct().ifEmpty { menu }
        val newWeather = readings.toList().ifEmpty { forecast }
        val newNavigation = maneuvers.toList().ifEmpty { turns }
        val resetWeather = weather != newWeather
        val resetNav = navigation != newNavigation
        if (menu == order && !resetWeather && !resetNav) return false
        if (DemoFeature.GARAGE !in order) garage.reset()
        if (DemoFeature.SOS_TEST !in order) sos.active?.let(sos::cancel)

        // Data can change before a receipt, or just before the BTU takes the display back.
        // Keep every rollback point valid even when a list shrinks or a page disappears.
        fun Cursor.updated(): Cursor {
            val selectFirst = feature !in order || (accepted == null && submitted == null)
            return copy(
                feature = if (selectFirst) order.first() else feature,
                opened = opened && !selectFirst,
                weatherIndex = if (resetWeather) 0 else weatherIndex,
                turnIndex = if (resetNav) 0 else turnIndex
            )
        }
        cursor = cursor.updated()
        accepted = accepted?.updated()
        submitted = submitted?.updated()
        menu = order
        weather = newWeather
        navigation = newNavigation
        return true
    }

    fun submit(): CockpitSnapshot {
        submitted = cursor
        val c = cursor
        val (index, count, sample) = when (c.feature) {
            DemoFeature.WEATHER -> Triple(c.weatherIndex, weather.size, weather[c.weatherIndex])
            DemoFeature.NAVIGATION -> Triple(c.turnIndex, navigation.size, navigation[c.turnIndex])
            DemoFeature.MUSIC -> Triple(c.track, tracks.size,
                DemoSample(tracks[c.track], if (c.playing) "Wiedergabe" else "Pausiert", ""))
            DemoFeature.VOLUME -> Triple(0, 1, DemoSample(
                "${c.volume * 10} %", if (c.volume == 0) "Stumm" else "Ton an", ""
            ))
            DemoFeature.GARAGE -> Triple(c.garageIndex, garage.targets.size, garage.sample(c.garageIndex))
            DemoFeature.SOS_TEST -> Triple(0, 1, sos.sample())
        }
        val title = sample.title.ifBlank { sample.detail.ifBlank { c.feature.label } }
        val detail = if (sample.title.isBlank()) "" else sample.detail
        val speech = sample.speech.takeIf { announce && it.isNotBlank() }
        announce = false
        // Only the built-in fixtures have structured direction and weather data.
        val icon = when (c.feature) {
            DemoFeature.WEATHER -> if (c.opened && weather == forecast) {
                when (index) {
                    0 -> IconId.WEATHER_SUN_AND_CLOUD
                    1 -> IconId.WEATHER_SUNNY
                    else -> IconId.WEATHER_RAIN
                }
            } else IconId.FORECAST
            DemoFeature.NAVIGATION -> if (c.opened && navigation == turns) {
                when (index) {
                    0 -> IconId.DA_TURN_RIGHT
                    1 -> IconId.DA_TURN_LEFT
                    else -> IconId.DA_TURN_ARRIVE
                }
            } else IconId.NAVIGATION
            DemoFeature.MUSIC -> IconId.MUSIC
            DemoFeature.VOLUME -> IconId.VOLUME
            DemoFeature.GARAGE, DemoFeature.SOS_TEST -> IconId.IC_NONE
        }
        return CockpitSnapshot(
            c.feature, c.opened, if (c.opened) index else menu.indexOf(c.feature),
            if (c.opened) count else menu.size,
            if (c.opened) title.displayLine() else c.feature.label,
            if (c.opened) detail.displayLine() else title.displayLine(),
            c.volume, c.playing, speech, garage.confirming, garage.count,
            if (c.opened && c.feature == DemoFeature.GARAGE) garage.targets[c.garageIndex] else null, icon.id
        )
    }

    fun accept() {
        accepted = submitted
        submitted = null
        garage.acknowledge()
    }

    fun revoke() {
        cursor = accepted ?: Cursor(feature = menu.first())
        submitted = null
        announce = false
        garage.reset()
    }

    fun open(feature: DemoFeature): Boolean {
        if (feature !in menu || (cursor.opened && cursor.feature == feature)) return false
        garage.reset()
        cursor = cursor.copy(feature = feature, opened = true)
        return true
    }

    fun step(forward: Boolean): Boolean {
        if (!cursor.opened) return false
        val delta = if (forward) 1 else -1
        val next = when (cursor.feature) {
            DemoFeature.WEATHER -> cursor.copy(weatherIndex = (cursor.weatherIndex + delta).mod(weather.size))
            DemoFeature.NAVIGATION -> cursor.copy(turnIndex = (cursor.turnIndex + delta).mod(navigation.size))
            else -> return false
        }
        if (next == cursor) return false
        cursor = next
        return true
    }

    fun press(button: FunctionId): Boolean {
        val c = cursor
        val next = when (button) {
            FunctionId.PREVIOUS, FunctionId.NEXT -> {
                val previous = button == FunctionId.PREVIOUS
                if (c.opened && c.feature == DemoFeature.GARAGE) {
                    garage.reset()
                    val target = c.garageIndex + if (previous) -1 else 1
                    cursor = c.copy(garageIndex = target.mod(garage.targets.size))
                    return true
                }
                if (c.opened) return press(if (previous) FunctionId.VOLUME_UP else FunctionId.VOLUME_DOWN)
                val index = menu.indexOf(c.feature) + if (previous) -1 else 1
                c.copy(feature = menu[index.mod(menu.size)])
            }
            FunctionId.SELECT -> when {
                !c.opened -> return open(c.feature)
                c.feature == DemoFeature.MUSIC -> c.copy(track = (c.track + 1) % tracks.size)
                c.feature == DemoFeature.VOLUME -> return press(FunctionId.VOLUME_MUTE)
                c.feature == DemoFeature.GARAGE -> return garage.select()
                c.feature == DemoFeature.SOS_TEST -> return sos.start()
                else -> {
                    announce = true
                    return true
                }
            }
            FunctionId.MENU -> {
                garage.reset()
                c.copy(opened = false)
            }
            FunctionId.BACK -> when {
                c.opened && c.feature == DemoFeature.MUSIC -> c.copy(playing = !c.playing)
                garage.confirming -> {
                    garage.reset("Test abgebrochen")
                    return true
                }
                else -> c.copy(opened = false)
            }
            FunctionId.VOLUME_UP -> c.copy(volume = minOf(c.volume + 1, 10))
            FunctionId.VOLUME_DOWN -> c.copy(volume = maxOf(c.volume - 1, 0))
            FunctionId.VOLUME_MUTE -> if (c.volume > 0) {
                c.copy(volume = 0, restoreVolume = c.volume)
            } else c.copy(volume = c.restoreVolume)
            else -> return false
        }
        if (next == c) return false
        cursor = next
        return true
    }
}
