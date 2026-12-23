package com.opensab.domain.audio

/**
 * Which stream a cue plays on. The notification stream keeps cues off the music volume the
 * handlebar controls, but silent mode and Do Not Disturb mute it, and with a headset on that left
 * the rider hearing nothing in the helmet. With a headset connected the cue rides the media channel,
 * at the cost of following the music volume.
 */
enum class CueChannel {
    NOTIFICATION,
    MEDIA,

    /** For the crash alert and nothing else: the silent mode of the phone does not mute it. */
    ALARM;

    companion object {
        fun forRoute(headsetConnected: Boolean): CueChannel =
            if (headsetConnected) MEDIA else NOTIFICATION

        /**
         * Where the tones and the voice of a crash alert go: into the helmet when they would be heard
         * there, and otherwise as an alarm. Android plays an alarm on the speaker as well as on the
         * headset, and during a call where the call is, so it is also the way in with the music at zero
         * or a conversation going on.
         */
        fun forAlert(headsetConnected: Boolean, mediaSilenced: Boolean, inCall: Boolean): CueChannel =
            if (headsetConnected && !mediaSilenced && !inCall) MEDIA else ALARM
    }
}
