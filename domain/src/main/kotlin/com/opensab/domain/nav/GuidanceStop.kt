package com.opensab.domain.nav

import com.opensab.logging.Log

/** The button that ends the guidance of [sourcePackage], as its last notification brought it. */
class GuidanceStop(val sourcePackage: String, private val fire: () -> Unit) {

    /** @return false when it could not be pressed, as with a `PendingIntent` its app has cancelled. */
    fun send(): Boolean = try {
        fire()
        true
    } catch (e: Exception) {
        // Not logged whole: the system may quote the intent, and the intent may say where the rider is going.
        Log.w("%s could not be told to stop guiding (%s)", sourcePackage, e.javaClass.simpleName)
        false
    }
}
