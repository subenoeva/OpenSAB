package com.opensab.domain.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class CueChannelTest {

    /**
     * With a headset on, the rider hears the cue in the helmet, and a phone in silent mode or Do
     * Not Disturb silences the notification stream: cues go out on the media channel instead.
     */
    @Test
    fun aConnectedHeadsetSendsCuesThroughTheMediaChannel() {
        assertEquals(CueChannel.MEDIA, CueChannel.forRoute(headsetConnected = true))
    }

    /** Without one the cue comes out of the phone, where the notification stream is the right one. */
    @Test
    fun withoutAHeadsetCuesStayOnTheNotificationChannel() {
        assertEquals(CueChannel.NOTIFICATION, CueChannel.forRoute(headsetConnected = false))
    }

    /** A silent phone in a pocket was the whole alert of a rider with no headset. */
    @Test
    fun withoutAHeadsetTheCrashAlertIsAnAlarm() {
        assertEquals(CueChannel.ALARM, CueChannel.forAlert(headsetConnected = false, mediaSilenced = false, inCall = false))
        assertEquals(CueChannel.ALARM, CueChannel.forAlert(headsetConnected = false, mediaSilenced = true, inCall = true))
    }

    @Test
    fun withAHeadsetTheCrashAlertGoesIntoTheHelmet() {
        assertEquals(CueChannel.MEDIA, CueChannel.forAlert(headsetConnected = true, mediaSilenced = false, inCall = false))
    }

    /** The music turned down to nothing, or stopped by a call, must not take the alert with it. */
    @Test
    fun aHeadsetWhereMediaIsNotHeardLeavesTheCrashAlertAsAnAlarm() {
        assertEquals(CueChannel.ALARM, CueChannel.forAlert(headsetConnected = true, mediaSilenced = true, inCall = false))
        assertEquals(CueChannel.ALARM, CueChannel.forAlert(headsetConnected = true, mediaSilenced = false, inCall = true))
    }
}
