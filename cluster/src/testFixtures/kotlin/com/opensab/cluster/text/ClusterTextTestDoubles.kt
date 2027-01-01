package com.opensab.cluster.text

import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.nav.route.RouteTextResolver
import com.opensab.domain.nav.route.RouteWord
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.weather.WmoCaption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.util.Locale

/**
 * Stable English stand-ins for tests that assert on real words — one of them as **bytes**, because
 * it pins a field regression by offset (`RootMenuPageProviderTest.encodesTheMusicItemWithATrackTitle…`).
 *
 * It is **not** an assertion about the translation, and nothing here is compared against
 * `values/strings.xml`. That a page takes its words from the resolver at all is what the `[TOKEN]`
 * lambdas of the copy tests prove, and only they prove it.
 *
 * Exhaustive and deliberately without an `else`, like the table it stands in for: a token added to
 * the engine must not compile here either.
 */
val englishClusterText = ClusterTextResolver { it.inEnglish() }

/** The words kept ready, with nobody reading them: they stay in English. */
val englishReadyText = ReadyClusterText(englishClusterText, CoroutineScope(Job().apply { cancel() }))

/** The caption half of the same stand-in, for the one page that paints a forecast. */
val englishWeatherCaptions = WeatherCaptionResolver { it.inEnglish() }

/** The figures of a ride as an English phone writes them. */
val englishRideFigures = object : RideFigures {
    override fun distance(meters: Double, unit: RideDistanceUnit): String {
        val miles = unit == RideDistanceUnit.MILES
        val value = meters / if (miles) 1_609.344 else 1_000.0
        return "%.${if (value >= 100) 0 else 1}f %s".format(Locale.ROOT, value, if (miles) "mi" else "km")
    }

    override fun clock(millis: Long): String = "%d:%02d".format(Locale.ROOT, millis / 3_600_000, millis / 60_000 % 60)
}

/** The name of each word of the own route, with the figures of an English cluster. */
val englishRouteWords = object : RouteTextResolver {
    override val locale: Locale = Locale.ENGLISH
    override fun resolve(word: RouteWord): String = word.name
}

/** The own route as that cluster writes it. */
val englishRouteWriter = RouteInstructionWriter(englishRouteWords)

/** Bundles the stand-ins into a single presentation double for JVM tests. */
val englishPresentation = ClusterPresentation(englishClusterText, englishWeatherCaptions, englishRouteWriter)

private fun ClusterToken.inEnglish(): String = when (this) {
    ClusterToken.HEADER_WEATHER -> "Weather"
    ClusterToken.HEADER_NAVIGATION -> "Navigation"
    ClusterToken.HEADER_PHONE -> "Phone"
    ClusterToken.HEADER_MESSAGES -> "Messages"
    ClusterToken.HEADER_MUSIC -> "Music"
    ClusterToken.HEADER_VOLUME -> "Volume"
    ClusterToken.HEADER_NAV_SHORT -> "Nav"
    ClusterToken.EMPTY_CALL -> "No Call"
    ClusterToken.EMPTY_DATA -> "No Data"
    ClusterToken.EMPTY_MESSAGES -> "No Messages"
    ClusterToken.EMPTY_NAVIGATION -> "No Navigation"
    ClusterToken.CALL_RINGING -> "Ringing"
    ClusterToken.CALL_UNKNOWN_NUMBER -> "Unknown number"
    ClusterToken.CALL_ANSWER_ON_PHONE -> "Answer on phone"
    ClusterToken.CALL_END_ON_PHONE -> "End on phone"
    ClusterToken.CALL_IN_CALL -> "In Call"
    ClusterToken.CALL_ENDED -> "Ended"
    ClusterToken.CALL_CALLING -> "Calling..."
    ClusterToken.CALL_FAILED -> "Call failed"
    ClusterToken.DIAL_SAY_A_NAME -> "Say a name"
    ClusterToken.DIAL_NOT_IN_CONTACTS -> "Not in contacts"
    ClusterToken.PHONE_KIND_MOBILE -> "Mobile"
    ClusterToken.PHONE_KIND_HOME -> "Home"
    ClusterToken.PHONE_KIND_WORK -> "Work"
    ClusterToken.PHONE_KIND_MAIN -> "Main"
    ClusterToken.PHONE_KIND_OTHER -> "Other"
    ClusterToken.CALL_MENU_BY_VOICE -> "By voice"
    ClusterToken.CALL_MENU_FAVORITES -> "Favorites"
    ClusterToken.MESSAGE_MENU_BY_VOICE -> "By voice"
    ClusterToken.MESSAGE_MENU_FAVORITES -> "Favorites"
    ClusterToken.MESSAGE_MENU_QUICK -> "Quick message"
    ClusterToken.QUICK_MESSAGE_UNCONFIRMED -> "Not confirmed"
    ClusterToken.REPLY_SAY_YOUR_MESSAGE -> "Say your message"
    ClusterToken.REPLY_SENDING -> "Sending..."
    ClusterToken.REPLY_SENT -> "Sent"
    ClusterToken.REPLY_NOT_SENT -> "Not sent"
    ClusterToken.VOLUME_MUTE -> "Mute"
    ClusterToken.HEADER_GARAGE -> "Garage"
    ClusterToken.GARAGE_SENDING -> "Sending..."
    ClusterToken.GARAGE_DONE -> "Done"
    ClusterToken.GARAGE_FAILED -> "Failed"
    ClusterToken.GARAGE_UNCERTAIN -> "Check door"
    ClusterToken.GARAGE_OPEN -> "Open?"
    ClusterToken.CRASH_TITLE -> "Crash"
    ClusterToken.CRASH_CANCEL -> "Cancel?"
    ClusterToken.CRASH_SENDING -> "Sending"
    ClusterToken.CRASH_SENT -> "Sent"
    ClusterToken.CRASH_FAILED -> "Not sent"
    ClusterToken.CRASH_RETRYING -> "Retrying"
    ClusterToken.CRASH_UNCONFIRMED -> "Uncertain"
    ClusterToken.CRASH_TEST -> "Test"
    ClusterToken.HEADER_RIDE -> "Ride"
    ClusterToken.RIDE_RECORDING -> "Recording"
    ClusterToken.RIDE_PAUSED -> "Paused"
    ClusterToken.RIDE_WAITING_GPS -> "Waiting GPS"
    ClusterToken.RIDE_GPS_OFF -> "GPS off"
    ClusterToken.RIDE_NEEDS_APP -> "Open the app"
    ClusterToken.RIDE_STOPPED -> "Stopped"
    ClusterToken.RIDE_MARK_SPOT -> "Mark spot"
    ClusterToken.RIDE_END_SAVE -> "End & save ride"
    ClusterToken.NAV_STOP -> "Stop navigation"
    ClusterToken.NAV_MENU_VOICE_SEARCH -> "Voice Search"
    ClusterToken.NAV_VOICE_LISTENING -> "Listening..."
    ClusterToken.NAV_LAUNCHING -> "Starting route..."
    ClusterToken.NAV_VOICE_NOTHING_UNDERSTOOD -> "Nothing understood"
    ClusterToken.NAV_VOICE_NO_APP -> "No navigation app"
    ClusterToken.NAV_VOICE_AMBIGUOUS -> "Select on phone"
    ClusterToken.NAV_VOICE_UNLOCK_PHONE -> "Unlock your phone"
    ClusterToken.NAV_VOICE_NO_NOTIFICATION_ACCESS -> "Allow notification access"
    ClusterToken.NAV_VOICE_APP_NOTIFICATIONS_OFF -> "Turn on Maps notifications"
    ClusterToken.LISTEN_NOTHING_UNDERSTOOD -> "I didn't catch that"
    ClusterToken.LISTEN_NO_PERMISSION -> "Microphone denied"
    ClusterToken.LISTEN_NO_RECOGNIZER -> "No voice input"
    ClusterToken.LISTEN_NETWORK -> "No network"
    ClusterToken.LISTEN_AUDIO -> "Microphone error"
    ClusterToken.LISTEN_SERVER -> "Voice service down"
    ClusterToken.LISTEN_CLIENT -> "Voice input error"
    ClusterToken.LISTEN_BUSY -> "Microphone busy"
    ClusterToken.LISTEN_LANGUAGE -> "Language unsupported"
    ClusterToken.LISTEN_UNKNOWN -> "Could not listen"
    ClusterToken.LISTEN_OPEN_APP -> "Open OpenSAB for mic"
    ClusterToken.LOADING -> "Loading"
    ClusterToken.MUSIC_ERROR -> "App Error"
    ClusterToken.WELCOME_CONNECTING -> "Connecting"
    ClusterToken.CALL_INCOMING -> "Incoming call"
}


private fun WmoCaption.inEnglish(): String = when (this) {
    WmoCaption.CLEAR -> "Clear"
    WmoCaption.MAINLY_CLEAR -> "Mainly clear"
    WmoCaption.PARTLY_CLOUDY -> "Partly cloudy"
    WmoCaption.OVERCAST -> "Overcast"
    WmoCaption.FOG -> "Fog"
    WmoCaption.RIME_FOG -> "Rime fog"
    WmoCaption.DRIZZLE -> "Drizzle"
    WmoCaption.FREEZING_DRIZZLE -> "Freezing drizzle"
    WmoCaption.RAIN -> "Rain"
    WmoCaption.FREEZING_RAIN -> "Freezing rain"
    WmoCaption.SNOW -> "Snow"
    WmoCaption.SNOW_GRAINS -> "Snow grains"
    WmoCaption.RAIN_SHOWERS -> "Rain showers"
    WmoCaption.SNOW_SHOWERS -> "Snow showers"
    WmoCaption.THUNDERSTORM -> "Thunderstorm"
    WmoCaption.THUNDERSTORM_WITH_HAIL -> "Thunderstorm with hail"
    WmoCaption.UNKNOWN -> "Unknown"
}
