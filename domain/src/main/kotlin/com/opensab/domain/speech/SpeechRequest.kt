package com.opensab.domain.speech

import java.util.Locale

/**
 * What to say, before it has a language. The engine builds these; the platform turns them into a
 * string.
 *
 * [arity] is how many arguments the phrase takes, and it is checked on construction: a phrase with
 * three placeholders spoken with two arguments is a defect that only shows up on the bike.
 *
 * [isMenuEntry] is whether it only names where the cursor is, which the rider may not want to hear.
 */
enum class SpeechToken(val arity: Int, val isMenuEntry: Boolean = false) {
    /** Says nothing of its own: it only carries a [SpeechRequest.help], so it is silent without help. */
    HELP_ONLY(0),

    /** {locality} — "The weather in Vigo" */
    WEATHER_FORECAST_MESSAGE(1),

    /** {hour, description, temperature} — "In 3 hours, partly cloudy, 21 degrees" */
    WEATHER_FORECAST_LINE(3),

    /**
     * {description, temperature} — "Now, partly cloudy, 21 degrees".
     *
     * Its own token because the current reading through [WEATHER_FORECAST_LINE], whose first
     * argument is a plural of hours, would say "in 0 hours", a thing nobody says.
     */
    WEATHER_CURRENT_LINE(2),

    /** {body} — the message read out loud */
    MESSAGE_READ(1),
    MESSAGE_READ_SUMMARY(1),

    /** {sender, appName} — "Message from Carlos on WhatsApp. Shall I read it?" */
    MESSAGE_PROMPT(2),

    /**
     * {sender} — the same question with the app left out.
     *
     * Not a nicety: `MessageInfo.appName` is nullable and `MessagingPackages.labelOf` returns null
     * outside the thirteen apps of the table. [SpeechRequest] checks arity on construction, so a
     * single two-argument token would make a label-less package throw on the bike, and an empty
     * string in its place would say "Message from Carlos on . Shall I read it?".
     */
    MESSAGE_PROMPT_SHORT(1),

    /**
     * {transcript} — what the rider dictated, read back before it goes.
     *
     * A pass-through template like [MESSAGE_READ]: it resolves to `%1$s` and adds no words of its
     * own. No forced locale, and that is not an omission — what is being read back is what the
     * rider just said, so the system voice is by construction the right one and `voiceLocaleFor`
     * would only ever guess at the alphabet of his own sentence.
     */
    MESSAGE_CONFIRM(1),

    /**
     * {name} — the candidate under the cursor, read out as it moves.
     *
     * A pass-through template like [MESSAGE_CONFIRM], and built on the state rather than on the
     * mount for the reason that makes the list usable with a helmet on: **moving the cursor reads
     * the new name**, and a redraw reads nothing.
     *
     * No forced locale. A person's name has no language, and picking one could only make the
     * pronunciation worse than the rider's own voice setting.
     */
    CALL_CONFIRM(1),

    /** {caller} — the caller's name or number. */
    CALL_RINGING(1),

    /** An incoming call whose caller is unknown or blank. */
    CALL_RINGING_UNKNOWN(0),

    /** {destination} — recognized by voice, read back before launching navigation. */
    NAV_CONFIRM(1),

    /**
     * {part} — one piece of the maneuver being repeated: the distance, the maneuver, the street.
     * A pass-through like [MESSAGE_READ]; each piece is its own phrase so a missing one is skipped
     * instead of leaving a dangling comma in the sentence.
     */
    NAV_MANEUVER(1),

    /** The view of the navigation page that ends the guidance. */
    NAV_STOP(0, isMenuEntry = true),

    // Carousel narration
    ROOT_WEATHER(2, isMenuEntry = true),
    ROOT_WEATHER_EMPTY(0, isMenuEntry = true),
    ROOT_NAVIGATION(0, isMenuEntry = true),
    ROOT_NAVIGATION_GUIDING(0, isMenuEntry = true),
    ROOT_CALL(0, isMenuEntry = true),
    ROOT_MESSAGE_UNREAD(1, isMenuEntry = true),
    ROOT_MESSAGE(0, isMenuEntry = true),
    ROOT_MUSIC_PLAYING(1, isMenuEntry = true),
    ROOT_MUSIC(0, isMenuEntry = true),
    ROOT_VOLUME(0, isMenuEntry = true),
    ROOT_GARAGE(0, isMenuEntry = true),
    ROOT_RIDE(0, isMenuEntry = true),

    // Submenu narration
    MENU_TITLE(1, isMenuEntry = true),
    CALL_MENU_VOICE(0, isMenuEntry = true),
    CALL_MENU_VOICE_DISABLED(0, isMenuEntry = true),
    CALL_MENU_FAVORITES(0, isMenuEntry = true),
    CALL_MENU_FAVORITES_EMPTY(0, isMenuEntry = true),
    MESSAGE_MENU_VOICE(0, isMenuEntry = true),
    MESSAGE_MENU_VOICE_DISABLED(0, isMenuEntry = true),
    MESSAGE_MENU_FAVORITES(0, isMenuEntry = true),
    MESSAGE_MENU_FAVORITES_EMPTY(0, isMenuEntry = true),
    MESSAGE_MENU_QUICK(0, isMenuEntry = true),
    NAV_MENU_VOICE(0, isMenuEntry = true),

    /** {action} — the name the rider gave it, on the garage page. */
    GARAGE_ACTION(1, isMenuEntry = true),

    // The ride being recorded
    RIDE_MENU_MARK(0, isMenuEntry = true),
    RIDE_MENU_END(0, isMenuEntry = true),

    /** {state, distance, minutes} — "Recording, 12 kilometers, 42 minutes" */
    RIDE_SUMMARY(3),

    /** {state, distance, hours, minutes} — the same from the first hour on. */
    RIDE_SUMMARY_HOURS(4),

    /** With no figures to say: nothing has been recorded yet in this session. */
    RIDE_STOPPED(0),
    RIDE_STARTED(0),
    RIDE_SPOT_MARKED(0),
    RIDE_SPOT_NO_GPS(0),

    /** Ended, not saved: nothing has been written yet when it is said. */
    RIDE_ENDED(0),
    RIDE_NOTHING_TO_SAVE(0),

    // Music & volume
    MUSIC_LIVE(0),
    MUSIC_LOADING(0),
    MUSIC_ERROR(0),
    VOLUME_LEVEL(1),
    VOLUME_MUTED(0),

    // Voice error/result pages
    VOICE_NOTHING_UNDERSTOOD(0),
    NAV_NOTHING_UNDERSTOOD(0),
    /** Help says BACK retries: true on the call, contact, reply and compose pages. */
    VOICE_FAILED(0),

    /** The destination search retries on SELECT and leaves on BACK, unlike the other four. */
    NAV_FAILED(0),

    /** Its help only says how to leave: the fix is on the phone, not on any key of this page. */
    VOICE_MIC_NEEDS_APP(0),
    VOICE_NO_MATCH(1),
    CALL_NOT_PLACED(1),
    MESSAGE_CHOOSING_REPLY(1),
    MESSAGE_SENT(0),
    /** Compose page: SELECT resends. */
    MESSAGE_NOT_SENT(0),

    // Quick messages
    /** {name} — the favorite under the cursor. */
    QUICK_MESSAGE_CONTACT(1, isMenuEntry = true),
    /** {phrase} — the phrase under the cursor. SELECT reviews it, it does not send it. */
    QUICK_MESSAGE_PHRASE(1, isMenuEntry = true),
    /** {name, phrase} — both halves of what SELECT is about to send. */
    QUICK_MESSAGE_CONFIRM(2),
    QUICK_MESSAGE_NOT_SENT(0),
    /** Handed to the phone and never confirmed: it may have arrived. */
    QUICK_MESSAGE_UNCONFIRMED(0),

    /** Reply page: BACK resends, and SELECT opens the quick replies instead. */
    REPLY_NOT_SENT(0),
    NAV_NO_APP_AVAILABLE(0),
    NAV_AMBIGUOUS_QUERY(0),
    NAV_UNLOCK_PHONE(0),
    NAV_NO_NOTIFICATION_ACCESS(0),
    NAV_APP_NOTIFICATIONS_OFF(0)
}

/**
 * Button help that depends on more than the phrase it goes with: the settings, the size of a list,
 * or a page that has nothing essential to say. Everything else keeps the help of its [SpeechToken].
 */
enum class SpeechHelp {
    /** How to move and open, until the rider has heard it once in the session. */
    CAROUSEL,
    /** SELECT opens what the entry shows, and there is nothing else to tell. */
    OPEN,
    /** Music and volume with "Handlebar Volume Control" off: up and down do nothing there. */
    MUSIC_WITHOUT_VOLUME,
    /** The same key that pauses resumes. */
    MUSIC_PAUSED,
    MUSIC_PAUSED_WITHOUT_VOLUME,
    VOLUME_WITHOUT_ARROWS,
    VOLUME_MUTED_WITHOUT_ARROWS,

    WEATHER,
    WEATHER_NO_DATA,
    /** Up and down go between the turn and what ends the guidance. */
    NAVIGATION,

    /** Guidance that cannot be ended from here: up and down do nothing. */
    NAVIGATION_WITHOUT_STOP,

    /** BACK leaves, and there is nothing else to tell. */
    LEAVE,
    /** Several entries, and BACK leaves. */
    LIST,
    /** Several contacts match what was said, and BACK listens again. */
    VOICE_RESULTS,
    /** One contact matches what was said, and BACK listens again. */
    VOICE_RESULT,
    /** The contact under the cursor gets a message, not a call. */
    MESSAGE_RECIPIENT,

    /** The ride page: BACK pauses, resumes or starts another, as the ride is. */
    RIDE_RECORDING,
    RIDE_PAUSED,
    RIDE_STOPPED,

    /** The cluster did not hand the screen over after connecting. */
    CLUSTER_KEEPS_SCREEN
}

/**
 * A phrase named rather than written: the engine cannot see `R`, so the only thing it can get wrong
 * on its own is how many arguments it hands over.
 *
 * [locale] forces the voice this one phrase is said in, and `null` — every phrase but one — is the
 * rider's own. It rides on the request and not on the synthesizer because the language belongs to
 * the *phrase*: the forecast is said in the rider's language and an incoming message in the one it
 * was written in, and both go through the same `PageVoice` in the same session.
 *
 * **It only makes sense on a phrase whose template adds no words of its own.** `MESSAGE_READ`
 * resolves to `%1$s`, so forcing Chinese on it says the message and nothing else; forcing Chinese
 * on `WEATHER_FORECAST_LINE` would say Spanish words with a Chinese voice. Today that is one token,
 * and the day it is two this comment is where the rule lives.
 *
 * That count is checked here, on construction, and not later in the resolver, because a phrase with
 * three placeholders spoken with two arguments is a defect that shows up on the bike and nowhere
 * else. A mismatched request refuses to exist instead of travelling down to the platform half,
 * which carries no test.
 */
data class SpeechRequest(
    val token: SpeechToken,
    val args: List<SpeechArg> = emptyList(),
    val locale: Locale? = null,
    /** Replaces the help of [token]; null keeps it. */
    val help: SpeechHelp? = null,
    /** A name can be an entry of a list or the answer to what the rider said, with the same words. */
    val isMenuEntry: Boolean = token.isMenuEntry
) {
    init {
        require(args.size == token.arity) {
            "SpeechToken.$token takes ${token.arity} arguments, got ${args.size}"
        }
    }

    /** Sugar for the call sites in the engine: it delegates, so there is one arity check, not two. */
    constructor(token: SpeechToken, vararg args: SpeechArg) : this(token, args.toList())

    companion object {
        fun helpOnly(help: SpeechHelp): SpeechRequest = SpeechRequest(SpeechToken.HELP_ONLY, help = help)
    }
}
