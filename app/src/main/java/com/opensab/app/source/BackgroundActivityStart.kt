package com.opensab.app.source

import android.app.ActivityOptions
import android.os.Build
import android.os.Bundle

/**
 * The options to fire a `PendingIntent` that opens a screen while OpenSAB is in the background. Since
 * Android 14 the sender has to lend its own right to do it, which it only has if the rider lets it
 * display over other apps. Refused, `send()` returns as if nothing had happened.
 */
internal fun backgroundActivityStartOptions(): Bundle? {
    val mode = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            @Suppress("DEPRECATION") ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        else -> return null
    }
    return ActivityOptions.makeBasic().apply { pendingIntentBackgroundActivityStartMode = mode }.toBundle()
}
