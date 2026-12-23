package com.opensab.cluster.mirror

import com.opensab.domain.call.CallStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId

/**
 * What a page knows and the cluster has no room for, handed to the phone next to the frame's twin.
 *
 * Built inside `PageProvider.mirror()`, so it is read at the same instant and from the same state as
 * the frame. It never feeds back into the frame: a richer template on the phone cannot change a
 * byte of what is written to the motorcycle.
 *
 * Text here is the source's own, not the shortened line the cluster received. It can carry names,
 * numbers and message bodies, so nothing may log it and not even `toString()` shows it.
 */
sealed interface MirrorContent {

    /** The title and the lines of the page already say everything. */
    data object Lines : MirrorContent

    /** The microphone is open and the page is waiting for the rider to speak. */
    data object Listening : MirrorContent

    /** Something is on its way and there is nothing to press for it. */
    data object Busy : MirrorContent

    /**
     * A list with a cursor. The position of an entry in [entries] is what
     * `PageProvider.onItemSelected` takes, so every entry here can be selected directly.
     */
    data class Items(val entries: List<MirrorItem>, val selectedIndex: Int) : MirrorContent

    data class Music(
        val title: String,
        val artist: String,
        val album: String?,
        val playing: Boolean
    ) : MirrorContent {
        override fun toString(): String = "Music(playing=$playing)"
    }

    data class Volume(val percent: Int, val muted: Boolean) : MirrorContent

    data class Navigation(
        val maneuver: ManeuverType,
        val distance: String,
        val instruction: String,
        val street: String,
        val eta: String?
    ) : MirrorContent {
        override fun toString(): String = "Navigation(maneuver=$maneuver)"
    }

    data class Weather(
        val location: String,
        val temperature: Int,
        val unit: String,
        val caption: String,
        val type: WeatherConditionType,
        val hours: List<MirrorForecastHour>
    ) : MirrorContent {
        override fun toString(): String = "Weather(type=$type, hours=${hours.size})"
    }

    /** [answerFailed] is a call the rider answered and that goes on ringing, [endFailed] one they ended and that goes on. */
    data class Call(
        val name: String,
        val number: String,
        val status: CallStatus,
        val answerFailed: Boolean = false,
        val endFailed: Boolean = false
    ) : MirrorContent {
        override fun toString(): String = "Call(status=$status)"
    }

    /** [body] is null while the page is still asking whether to read it. */
    data class Message(val sender: String, val appName: String?, val body: String?) : MirrorContent {
        override fun toString(): String = "Message(appName=$appName, bodyChars=${body?.length})"
    }
}

/**
 * One entry of [MirrorContent.Items]. [enabled] is false when opening it leads nowhere right now.
 *
 * [subject] is the object the entry stands for, under the rules of [MirrorAction.subject]. A touch
 * says a place in the list, so it selects the entry only while that object is still in it.
 */
data class MirrorItem(
    val title: String,
    val lines: List<String> = emptyList(),
    val icon: IconId = IconId.IC_NONE,
    val accent: ColorId,
    val enabled: Boolean = true,
    val subject: Any
) {
    override fun toString(): String = "MirrorItem(icon=$icon, enabled=$enabled)"
}

/** [timestamp] is epoch millis: the clock format belongs to the phone, not to the engine. */
data class MirrorForecastHour(
    val timestamp: Long,
    val temperature: Int,
    val caption: String,
    val type: WeatherConditionType
)
