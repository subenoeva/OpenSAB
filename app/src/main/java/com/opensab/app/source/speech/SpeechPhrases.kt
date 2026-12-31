package com.opensab.app.source.speech

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechQuantity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.speech.SpeechWord

/**
 * The resources of one phrase, one per kind of cluster: the same situation is said differently on
 * a TFT screen than on a segment display.
 *
 * The dimension lives in this table and not in [SpeechRequest] because the cluster belongs to the
 * vehicle of the session, not to the request; `VehicleCapabilitiesHolder` owns that fact.
 *
 * The single-resource constructor is the "does not diverge" case, so no string is duplicated.
 *
 * A wording of [Resources.ID_NULL] is a phrase that is only help, and [help] takes the [HandlebarNames] as arguments.
 */
data class SpeechPhrases(
    @StringRes val tft: Int,
    @StringRes val indicator: Int,
    @StringRes val help: Int? = null
) {

    constructor(@StringRes both: Int, @StringRes help: Int? = null) : this(both, both, help)

    /** Before a motorcycle is identified, `segmentDisplay` is false and the phrase reads as TFT. */
    fun forCluster(segmentDisplay: Boolean): Int =
        if (segmentDisplay) indicator else tft
}

/**
 * Exhaustive over [SpeechToken] and deliberately without an `else` branch: a token added to the
 * engine must not compile until somebody has given it a phrase, in `values/` and `values-es/`.
 */
fun SpeechToken.phrases(): SpeechPhrases = when (this) {
    SpeechToken.HELP_ONLY -> SpeechPhrases(Resources.ID_NULL)
    SpeechToken.WEATHER_FORECAST_MESSAGE -> SpeechPhrases(R.string.speech_weather_forecast_message)
    SpeechToken.WEATHER_FORECAST_LINE -> SpeechPhrases(R.string.speech_weather_forecast_line)
    SpeechToken.WEATHER_CURRENT_LINE -> SpeechPhrases(R.string.speech_weather_current_line)
    SpeechToken.MESSAGE_READ -> SpeechPhrases(
        both = R.string.speech_message_read,
        help = R.string.speech_message_read_help
    )
    SpeechToken.MESSAGE_READ_SUMMARY -> SpeechPhrases(
        both = R.string.speech_message_read_summary,
        help = R.string.speech_message_read_help
    )
    SpeechToken.MESSAGE_PROMPT -> SpeechPhrases(
        both = R.string.speech_message_prompt,
        help = R.string.speech_message_prompt_help
    )
    SpeechToken.MESSAGE_PROMPT_SHORT -> SpeechPhrases(
        both = R.string.speech_message_prompt_short,
        help = R.string.speech_message_prompt_help
    )
    SpeechToken.MESSAGE_CONFIRM -> SpeechPhrases(
        both = R.string.speech_message_confirm,
        help = R.string.speech_message_confirm_help
    )
    SpeechToken.CALL_CONFIRM -> SpeechPhrases(
        both = R.string.speech_call_confirm,
        help = R.string.speech_call_confirm_help
    )
    SpeechToken.CALL_RINGING -> SpeechPhrases(
        both = R.string.speech_call_ringing,
        help = R.string.speech_call_ringing_help
    )
    SpeechToken.CALL_RINGING_UNKNOWN -> SpeechPhrases(
        both = R.string.speech_call_ringing_unknown,
        help = R.string.speech_call_ringing_help
    )
    SpeechToken.NAV_CONFIRM -> SpeechPhrases(
        both = R.string.speech_nav_confirm,
        help = R.string.speech_nav_confirm_help
    )
    SpeechToken.NAV_MANEUVER -> SpeechPhrases(R.string.speech_nav_maneuver)
    SpeechToken.NAV_STOP -> SpeechPhrases(
        both = R.string.speech_nav_stop,
        help = R.string.speech_nav_stop_help
    )

    // Carousel narration
    SpeechToken.ROOT_WEATHER -> SpeechPhrases(
        both = R.string.speech_root_weather,
        help = R.string.speech_root_weather_help
    )
    SpeechToken.ROOT_WEATHER_EMPTY -> SpeechPhrases(
        both = R.string.speech_root_weather_empty,
        help = R.string.speech_help_open
    )
    SpeechToken.ROOT_NAVIGATION -> SpeechPhrases(
        both = R.string.speech_root_navigation,
        help = R.string.speech_root_navigation_help
    )
    SpeechToken.ROOT_NAVIGATION_GUIDING -> SpeechPhrases(
        both = R.string.speech_root_navigation_guiding,
        help = R.string.speech_root_navigation_guiding_help
    )
    SpeechToken.ROOT_CALL -> SpeechPhrases(
        both = R.string.speech_root_call,
        help = R.string.speech_root_call_help
    )
    SpeechToken.ROOT_MESSAGE_UNREAD -> SpeechPhrases(
        both = R.string.speech_root_message_unread,
        help = R.string.speech_help_open
    )
    SpeechToken.ROOT_MESSAGE -> SpeechPhrases(
        both = R.string.speech_root_message,
        help = R.string.speech_root_message_help
    )
    SpeechToken.ROOT_MUSIC_PLAYING -> SpeechPhrases(
        both = R.string.speech_root_music_playing,
        help = R.string.speech_root_music_playing_help
    )
    SpeechToken.ROOT_MUSIC -> SpeechPhrases(
        both = R.string.speech_root_music,
        help = R.string.speech_root_music_help
    )
    SpeechToken.ROOT_VOLUME -> SpeechPhrases(
        both = R.string.speech_root_volume,
        help = R.string.speech_help_open
    )
    SpeechToken.ROOT_GARAGE -> SpeechPhrases(
        both = R.string.speech_root_garage,
        help = R.string.speech_root_garage_help
    )
    SpeechToken.ROOT_RIDE -> SpeechPhrases(
        both = R.string.speech_root_ride,
        help = R.string.speech_root_ride_help
    )
    SpeechToken.GARAGE_ACTION -> SpeechPhrases(
        both = R.string.speech_garage_action,
        help = R.string.speech_garage_action_help
    )

    // Submenu narration
    SpeechToken.MENU_TITLE -> SpeechPhrases(R.string.speech_menu_title)
    SpeechToken.CALL_MENU_VOICE -> SpeechPhrases(
        both = R.string.speech_call_menu_voice,
        help = R.string.speech_call_menu_voice_help
    )
    SpeechToken.CALL_MENU_VOICE_DISABLED -> SpeechPhrases(R.string.speech_call_menu_voice_disabled)
    SpeechToken.CALL_MENU_FAVORITES -> SpeechPhrases(
        both = R.string.speech_call_menu_favorites,
        help = R.string.speech_call_menu_favorites_help
    )
    SpeechToken.CALL_MENU_FAVORITES_EMPTY -> SpeechPhrases(R.string.speech_call_menu_favorites_empty)
    SpeechToken.MESSAGE_MENU_VOICE -> SpeechPhrases(
        both = R.string.speech_message_menu_voice,
        help = R.string.speech_message_menu_voice_help
    )
    SpeechToken.MESSAGE_MENU_VOICE_DISABLED -> SpeechPhrases(R.string.speech_message_menu_voice_disabled)
    SpeechToken.MESSAGE_MENU_FAVORITES -> SpeechPhrases(
        both = R.string.speech_message_menu_favorites,
        help = R.string.speech_message_menu_favorites_help
    )
    SpeechToken.MESSAGE_MENU_FAVORITES_EMPTY -> SpeechPhrases(R.string.speech_message_menu_favorites_empty)
    SpeechToken.MESSAGE_MENU_QUICK -> SpeechPhrases(
        both = R.string.speech_message_menu_quick,
        help = R.string.speech_message_menu_favorites_help
    )
    SpeechToken.NAV_MENU_VOICE -> SpeechPhrases(
        both = R.string.speech_nav_menu_voice,
        help = R.string.speech_nav_menu_voice_help
    )

    // The ride being recorded
    SpeechToken.RIDE_MENU_MARK -> SpeechPhrases(
        both = R.string.speech_ride_menu_mark,
        help = R.string.speech_ride_menu_help
    )
    SpeechToken.RIDE_MENU_END -> SpeechPhrases(
        both = R.string.speech_ride_menu_end,
        help = R.string.speech_ride_menu_help
    )
    SpeechToken.RIDE_SUMMARY -> SpeechPhrases(R.string.speech_ride_summary)
    SpeechToken.RIDE_SUMMARY_HOURS -> SpeechPhrases(R.string.speech_ride_summary_hours)
    SpeechToken.RIDE_STOPPED -> SpeechPhrases(R.string.speech_ride_stopped)
    SpeechToken.RIDE_STARTED -> SpeechPhrases(R.string.speech_ride_started)
    SpeechToken.RIDE_SPOT_MARKED -> SpeechPhrases(R.string.speech_ride_spot_marked)
    SpeechToken.RIDE_SPOT_NO_GPS -> SpeechPhrases(R.string.speech_ride_spot_no_gps)
    SpeechToken.RIDE_ENDED -> SpeechPhrases(R.string.speech_ride_ended)
    SpeechToken.RIDE_NOTHING_TO_SAVE -> SpeechPhrases(R.string.speech_ride_nothing_to_save)

    // Music & volume
    SpeechToken.MUSIC_LIVE -> SpeechPhrases(
        both = R.string.speech_music_live,
        help = R.string.speech_music_live_help
    )
    SpeechToken.MUSIC_LOADING -> SpeechPhrases(
        both = R.string.speech_music_loading,
        help = R.string.speech_music_loading_help
    )
    SpeechToken.MUSIC_ERROR -> SpeechPhrases(
        both = R.string.speech_music_error,
        help = R.string.speech_music_error_help
    )
    SpeechToken.VOLUME_LEVEL -> SpeechPhrases(
        both = R.string.speech_volume_level,
        help = R.string.speech_volume_level_help
    )
    SpeechToken.VOLUME_MUTED -> SpeechPhrases(
        both = R.string.speech_volume_muted,
        help = R.string.speech_volume_muted_help
    )

    // Voice error/result pages
    SpeechToken.VOICE_NOTHING_UNDERSTOOD -> SpeechPhrases(
        both = R.string.speech_voice_nothing_understood,
        help = R.string.speech_voice_nothing_understood_help
    )
    SpeechToken.NAV_NOTHING_UNDERSTOOD -> SpeechPhrases(
        both = R.string.speech_nav_nothing_understood,
        help = R.string.speech_nav_nothing_understood_help
    )
    SpeechToken.VOICE_FAILED -> SpeechPhrases(
        both = R.string.speech_voice_failed,
        help = R.string.speech_voice_failed_help
    )
    SpeechToken.NAV_FAILED -> SpeechPhrases(
        both = R.string.speech_voice_failed,
        help = R.string.speech_nav_failed_help
    )
    SpeechToken.VOICE_MIC_NEEDS_APP -> SpeechPhrases(
        both = R.string.speech_voice_mic_needs_app,
        help = R.string.speech_voice_mic_needs_app_help
    )
    SpeechToken.VOICE_NO_MATCH -> SpeechPhrases(
        both = R.string.speech_voice_no_match,
        help = R.string.speech_voice_no_match_help
    )
    SpeechToken.CALL_NOT_PLACED -> SpeechPhrases(
        both = R.string.speech_call_not_placed,
        help = R.string.speech_call_not_placed_help
    )
    SpeechToken.MESSAGE_CHOOSING_REPLY -> SpeechPhrases(
        both = R.string.speech_message_choosing_reply,
        help = R.string.speech_message_choosing_reply_help
    )
    SpeechToken.MESSAGE_SENT -> SpeechPhrases(R.string.speech_message_sent)
    SpeechToken.MESSAGE_NOT_SENT -> SpeechPhrases(
        both = R.string.speech_message_not_sent,
        help = R.string.speech_message_not_sent_help
    )
    SpeechToken.QUICK_MESSAGE_CONTACT -> SpeechPhrases(
        both = R.string.speech_quick_message_contact,
        help = R.string.speech_quick_message_contact_help
    )
    SpeechToken.QUICK_MESSAGE_PHRASE -> SpeechPhrases(
        both = R.string.speech_quick_message_phrase,
        help = R.string.speech_quick_message_phrase_help
    )
    SpeechToken.QUICK_MESSAGE_CONFIRM -> SpeechPhrases(
        both = R.string.speech_quick_message_confirm,
        help = R.string.speech_quick_message_confirm_help
    )
    SpeechToken.QUICK_MESSAGE_NOT_SENT -> SpeechPhrases(
        both = R.string.speech_message_not_sent,
        help = R.string.speech_quick_message_not_sent_help
    )
    SpeechToken.QUICK_MESSAGE_UNCONFIRMED -> SpeechPhrases(R.string.speech_quick_message_unconfirmed)
    SpeechToken.REPLY_NOT_SENT -> SpeechPhrases(
        both = R.string.speech_message_not_sent,
        help = R.string.speech_reply_not_sent_help
    )
    SpeechToken.NAV_NO_APP_AVAILABLE -> SpeechPhrases(
        both = R.string.speech_nav_no_app_available,
        help = R.string.speech_nav_no_app_available_help
    )
    SpeechToken.NAV_AMBIGUOUS_QUERY -> SpeechPhrases(
        both = R.string.speech_nav_ambiguous_query,
        help = R.string.speech_nav_ambiguous_query_help
    )
    SpeechToken.NAV_UNLOCK_PHONE -> SpeechPhrases(
        both = R.string.speech_nav_unlock_phone,
        help = R.string.speech_nav_unlock_phone_help
    )
    SpeechToken.NAV_NO_NOTIFICATION_ACCESS -> SpeechPhrases(
        both = R.string.speech_nav_no_notification_access,
        help = R.string.speech_nav_no_notification_access_help
    )
    SpeechToken.NAV_APP_NOTIFICATIONS_OFF -> SpeechPhrases(
        both = R.string.speech_nav_app_notifications_off,
        help = R.string.speech_nav_app_notifications_off_help
    )
}

/** Exhaustive over [SpeechHelp] and deliberately without an `else` branch, like the phrase table. */
@StringRes
fun SpeechHelp.string(): Int = when (this) {
    SpeechHelp.CAROUSEL -> R.string.speech_help_carousel
    SpeechHelp.OPEN -> R.string.speech_help_open
    SpeechHelp.MUSIC_PAUSED -> R.string.speech_help_music_paused
    SpeechHelp.MUSIC_PAUSED_WITHOUT_VOLUME -> R.string.speech_help_music_paused_without_volume
    SpeechHelp.MUSIC_WITHOUT_VOLUME -> R.string.speech_help_music_without_volume
    SpeechHelp.VOLUME_WITHOUT_ARROWS -> R.string.speech_help_volume_without_arrows
    SpeechHelp.VOLUME_MUTED_WITHOUT_ARROWS -> R.string.speech_help_volume_muted_without_arrows
    SpeechHelp.WEATHER -> R.string.speech_weather_forecast_message_help
    SpeechHelp.WEATHER_NO_DATA -> R.string.speech_help_weather_no_data
    SpeechHelp.NAVIGATION -> R.string.speech_help_navigation
    SpeechHelp.NAVIGATION_WITHOUT_STOP -> R.string.speech_help_navigation_without_stop
    SpeechHelp.LEAVE -> R.string.speech_help_leave
    SpeechHelp.LIST -> R.string.speech_help_list
    SpeechHelp.VOICE_RESULTS -> R.string.speech_help_voice_results
    SpeechHelp.VOICE_RESULT -> R.string.speech_help_voice_result
    SpeechHelp.MESSAGE_RECIPIENT -> R.string.speech_help_message_recipient
    SpeechHelp.RIDE_RECORDING -> R.string.speech_help_ride_recording
    SpeechHelp.RIDE_PAUSED -> R.string.speech_help_ride_paused
    SpeechHelp.RIDE_STOPPED -> R.string.speech_help_ride_stopped
    SpeechHelp.CLUSTER_KEEPS_SCREEN -> R.string.speech_help_cluster_keeps_screen
}

/** The help this request ends with, if any: its own, or else the one of its token. */
@StringRes
fun SpeechRequest.helpString(): Int? = help?.string() ?: token.phrases().help

/**
 * What the help calls the buttons. Every help string gets them in this order: `%1$s` SELECT,
 * `%2$s` BACK, `%3$s` how to reach MENU, `%4$s` the buttons as a whole, `%5$s` PREVIOUS and
 * `%6$s` NEXT. No help may place a button on its own: only [FOUR_WAY_PAD] knows where they are.
 */
enum class HandlebarNames(
    @StringRes val select: Int,
    @StringRes val back: Int,
    @StringRes val menu: Int,
    @StringRes val buttons: Int,
    @StringRes val previous: Int,
    @StringRes val next: Int
) {
    /** The rider's own view of the pad: where each press goes. */
    FOUR_WAY_PAD(
        select = R.string.speech_button_pad_select,
        back = R.string.speech_button_pad_back,
        menu = R.string.speech_button_pad_menu,
        buttons = R.string.speech_button_pad_all,
        previous = R.string.speech_button_pad_previous,
        next = R.string.speech_button_pad_next
    ),

    /** Any other layout, or one nobody has checked: the names of the functions. */
    GENERIC(
        select = R.string.speech_button_select,
        back = R.string.speech_button_back,
        menu = R.string.speech_button_menu,
        buttons = R.string.speech_button_all,
        previous = R.string.speech_button_previous,
        next = R.string.speech_button_next
    );

    val inOrder: List<Int> get() = listOf(select, back, menu, buttons, previous, next)

    companion object {
        fun of(fourWayPad: Boolean): HandlebarNames = if (fourWayPad) FOUR_WAY_PAD else GENERIC
    }
}

/**
 * Exhaustive over [SpeechQuantity] and deliberately without an `else` branch, like the phrase
 * table. No cluster dimension here: "three hours" is three hours on both displays.
 */
@PluralsRes
fun SpeechQuantity.plural(): Int = when (this) {
    SpeechQuantity.HOURS -> R.plurals.speech_quantity_hours
    SpeechQuantity.DEGREES -> R.plurals.speech_quantity_degrees
    SpeechQuantity.PERCENT -> R.plurals.speech_quantity_percent
    SpeechQuantity.KILOMETERS -> R.plurals.speech_quantity_kilometers
    SpeechQuantity.MILES -> R.plurals.speech_quantity_miles
    SpeechQuantity.MINUTES -> R.plurals.speech_quantity_minutes
}

/** Exhaustive over [SpeechWord] and deliberately without an `else` branch. */
@StringRes
fun SpeechWord.string(): Int = when (this) {
    SpeechWord.WEATHER_SUNNY -> R.string.speech_word_weather_sunny
    SpeechWord.WEATHER_CLEAR -> R.string.speech_word_weather_clear
    SpeechWord.WEATHER_CLOUDY -> R.string.speech_word_weather_cloudy
    SpeechWord.WEATHER_SUN_AND_CLOUD -> R.string.speech_word_weather_sun_and_cloud
    SpeechWord.WEATHER_RAIN -> R.string.speech_word_weather_rain
    SpeechWord.WEATHER_STORM -> R.string.speech_word_weather_storm
    SpeechWord.WEATHER_SNOW -> R.string.speech_word_weather_snow
    SpeechWord.WEATHER_FOG -> R.string.speech_word_weather_fog
    SpeechWord.WEATHER_UNKNOWN -> R.string.speech_word_weather_unknown
    SpeechWord.NAV_STRAIGHT -> R.string.speech_word_nav_straight
    SpeechWord.NAV_TURN_SLIGHT_LEFT -> R.string.speech_word_nav_turn_slight_left
    SpeechWord.NAV_TURN_LEFT -> R.string.speech_word_nav_turn_left
    SpeechWord.NAV_TURN_SHARP_LEFT -> R.string.speech_word_nav_turn_sharp_left
    SpeechWord.NAV_TURN_SLIGHT_RIGHT -> R.string.speech_word_nav_turn_slight_right
    SpeechWord.NAV_TURN_RIGHT -> R.string.speech_word_nav_turn_right
    SpeechWord.NAV_TURN_SHARP_RIGHT -> R.string.speech_word_nav_turn_sharp_right
    SpeechWord.NAV_UTURN -> R.string.speech_word_nav_uturn
    SpeechWord.NAV_ROUNDABOUT -> R.string.speech_word_nav_roundabout
    SpeechWord.NAV_DESTINATION -> R.string.speech_word_nav_destination
    SpeechWord.MENU_PHONE -> R.string.speech_word_menu_phone
    SpeechWord.MENU_MESSAGES -> R.string.speech_word_menu_messages
    SpeechWord.MENU_NAVIGATION -> R.string.speech_word_menu_navigation
    SpeechWord.MENU_RIDE -> R.string.speech_word_menu_ride
    SpeechWord.RIDE_RECORDING -> R.string.speech_word_ride_recording
    SpeechWord.RIDE_PAUSED -> R.string.speech_word_ride_paused
    SpeechWord.RIDE_WAITING_GPS -> R.string.speech_word_ride_waiting_gps
    SpeechWord.RIDE_GPS_OFF -> R.string.speech_word_ride_gps_off
    SpeechWord.RIDE_NEEDS_APP -> R.string.speech_word_ride_needs_app
    SpeechWord.RIDE_STOPPED -> R.string.speech_word_ride_stopped
}
