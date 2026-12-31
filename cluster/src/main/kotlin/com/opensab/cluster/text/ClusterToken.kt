package com.opensab.cluster.text

import com.opensab.sab.protocol.projection.ProjectionBuffer

/**
 * What the cluster cuts a text field to, and it cuts in silence.
 *
 * The two numbers belong to the codec (`ProjectionBuffer`), so they are quoted here rather than
 * written again: a budget that drifted from the encoder would pass a test and truncate on the
 * motorcycle.
 */
enum class TextBudget(val maxBytes: Int) {
    LINE(ProjectionBuffer.MAX_TEXT_BYTES),
    POPUP(ProjectionBuffer.MAX_POPUP_TEXT_BYTES)
}

/**
 * Everything the instrument cluster says, named rather than written.
 *
 * The engine sees neither Android nor `R`, so a page names the sentence with one of these and
 * something below the seam says it in a language.
 *
 * **No arguments, and that is deliberate.** The voice needed `SpeechArg` because its phrases are
 * templates — "Message from {sender} on {app}". None of these is: a sender or a contact name
 * reaches the frame as *data*, in its own slot, never substituted inside a sentence. The day one of
 * them needs a template, `ClusterArg` is one file and a check at construction, exactly where it is
 * already written for the voice.
 */
enum class ClusterToken(val budget: TextBudget) {

    // ── Carousel headers ────────────────────────────────────────────────────
    HEADER_WEATHER(TextBudget.LINE),
    HEADER_NAVIGATION(TextBudget.LINE),
    HEADER_PHONE(TextBudget.LINE),
    HEADER_MESSAGES(TextBudget.LINE),
    HEADER_MUSIC(TextBudget.LINE),
    HEADER_VOLUME(TextBudget.LINE),

    /** The live navigation screen wears the short one; only its standby says the whole word. */
    HEADER_NAV_SHORT(TextBudget.LINE),

    // ── Standby lines ───────────────────────────────────────────────────────
    EMPTY_CALL(TextBudget.LINE),
    EMPTY_DATA(TextBudget.LINE),
    EMPTY_MESSAGES(TextBudget.LINE),
    EMPTY_NAVIGATION(TextBudget.LINE),

    // ── Call state ──────────────────────────────────────────────────────────
    CALL_RINGING(TextBudget.LINE),

    /** There is a call and nothing says whose. */
    CALL_UNKNOWN_NUMBER(TextBudget.LINE),

    /** Answered and still ringing: only the phone itself can answer it now. */
    CALL_ANSWER_ON_PHONE(TextBudget.LINE),

    /** Turned down or hung up and still there: only the phone itself can end it now. */
    CALL_END_ON_PHONE(TextBudget.LINE),
    CALL_IN_CALL(TextBudget.LINE),
    CALL_ENDED(TextBudget.LINE),
    CALL_CALLING(TextBudget.LINE),
    CALL_FAILED(TextBudget.LINE),

    // ── Voice dialling ──────────────────────────────────────────────────────
    DIAL_SAY_A_NAME(TextBudget.LINE),
    DIAL_NOT_IN_CONTACTS(TextBudget.LINE),

    // ── Number kinds ────────────────────────────────────────────────────────
    PHONE_KIND_MOBILE(TextBudget.LINE),
    PHONE_KIND_HOME(TextBudget.LINE),
    PHONE_KIND_WORK(TextBudget.LINE),
    PHONE_KIND_MAIN(TextBudget.LINE),
    PHONE_KIND_OTHER(TextBudget.LINE),

    // ── Call menu ───────────────────────────────────────────────────────────
    CALL_MENU_BY_VOICE(TextBudget.LINE),
    CALL_MENU_FAVORITES(TextBudget.LINE),

    // ── Message menu ─────────────────────────────────────────────────────────
    MESSAGE_MENU_BY_VOICE(TextBudget.LINE),
    MESSAGE_MENU_FAVORITES(TextBudget.LINE),
    MESSAGE_MENU_QUICK(TextBudget.LINE),
    QUICK_MESSAGE_UNCONFIRMED(TextBudget.LINE),

    // ── Message reply ───────────────────────────────────────────────────────
    REPLY_SAY_YOUR_MESSAGE(TextBudget.LINE),
    REPLY_SENDING(TextBudget.LINE),
    REPLY_SENT(TextBudget.LINE),
    REPLY_NOT_SENT(TextBudget.LINE),

    // ── Volume ──────────────────────────────────────────────────────────────
    VOLUME_MUTE(TextBudget.LINE),

    // ── Garage ──────────────────────────────────────────────────────────────
    HEADER_GARAGE(TextBudget.LINE),
    GARAGE_SENDING(TextBudget.LINE),

    /** The server accepted the request, which is all a webhook can tell: it is not "the door is open". */
    GARAGE_DONE(TextBudget.LINE),
    GARAGE_FAILED(TextBudget.LINE),

    /** Sent, but no answer came back: the door may have moved, so it must not read as a failure. */
    GARAGE_UNCERTAIN(TextBudget.LINE),
    GARAGE_OPEN(TextBudget.LINE),

    // ── Crash alert ─────────────────────────────────────────────────────────
    /** The header of the countdown. How it ended goes under "SOS", which says what was sent or not. */
    CRASH_TITLE(TextBudget.LINE),
    CRASH_CANCEL(TextBudget.LINE),
    CRASH_SENDING(TextBudget.LINE),
    CRASH_SENT(TextBudget.LINE),
    CRASH_FAILED(TextBudget.LINE),
    CRASH_RETRYING(TextBudget.LINE),

    /** The phone could not tell whether the SMS went out, so it must not read as sent. */
    CRASH_UNCONFIRMED(TextBudget.LINE),
    CRASH_TEST(TextBudget.LINE),

    // ── Ride ────────────────────────────────────────────────────────────────
    HEADER_RIDE(TextBudget.LINE),
    RIDE_RECORDING(TextBudget.LINE),
    RIDE_PAUSED(TextBudget.LINE),
    RIDE_WAITING_GPS(TextBudget.LINE),
    RIDE_GPS_OFF(TextBudget.LINE),

    /** Location only comes back with the app in the foreground: opening it once is the whole fix. */
    RIDE_NEEDS_APP(TextBudget.LINE),
    RIDE_STOPPED(TextBudget.LINE),
    RIDE_MARK_SPOT(TextBudget.LINE),
    RIDE_END_SAVE(TextBudget.LINE),

    // ── Navigation ──────────────────────────────────────────────────────────
    NAV_STOP(TextBudget.LINE),

    // ── Navigation voice search ─────────────────────────────────────────────
    NAV_MENU_VOICE_SEARCH(TextBudget.LINE),
    NAV_VOICE_LISTENING(TextBudget.LINE),
    NAV_LAUNCHING(TextBudget.LINE),
    NAV_VOICE_NOTHING_UNDERSTOOD(TextBudget.LINE),
    NAV_VOICE_NO_APP(TextBudget.LINE),
    NAV_VOICE_AMBIGUOUS(TextBudget.LINE),
    NAV_VOICE_UNLOCK_PHONE(TextBudget.LINE),
    NAV_VOICE_NO_NOTIFICATION_ACCESS(TextBudget.LINE),
    NAV_VOICE_APP_NOTIFICATIONS_OFF(TextBudget.LINE),

    // ── Listening ───────────────────────────────────────────────────────────
    /**
     * Not a failure of the recogniser: it heard, and there was nothing there. It sits with the nine
     * failures because the rider does the same thing about it — press and speak again.
     */
    LISTEN_NOTHING_UNDERSTOOD(TextBudget.LINE),

    LISTEN_NO_PERMISSION(TextBudget.LINE),
    LISTEN_NO_RECOGNIZER(TextBudget.LINE),
    LISTEN_NETWORK(TextBudget.LINE),
    LISTEN_AUDIO(TextBudget.LINE),
    LISTEN_SERVER(TextBudget.LINE),
    LISTEN_CLIENT(TextBudget.LINE),
    LISTEN_BUSY(TextBudget.LINE),
    LISTEN_LANGUAGE(TextBudget.LINE),
    LISTEN_UNKNOWN(TextBudget.LINE),

    /**
     * The microphone exists and is granted, but Android will not lend it to a service that was
     * started with the app out of sight. Opening the app is what fixes it, so that is what it says.
     */
    LISTEN_OPEN_APP(TextBudget.LINE),

    // ── Music loading & error ───────────────────────────────────────────────
    LOADING(TextBudget.LINE),
    MUSIC_ERROR(TextBudget.LINE),

    // ── Welcome ─────────────────────────────────────────────────────────────
    /** Under the name of the app, while the cluster is still being asked for its screen. */
    WELCOME_CONNECTING(TextBudget.LINE),

    // ── Popups ──────────────────────────────────────────────────────────────
    /** In the place of a caller with neither a name nor a number. */
    CALL_INCOMING(TextBudget.POPUP)
}

