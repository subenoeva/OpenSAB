package com.opensab.app.source.power

import android.content.Context
import com.opensab.app.source.music.AndroidWakeLockSeam

/** Keeps the processor awake until it is closed or [timeoutMillis] pass. Null when the phone gave no lock. */
internal fun holdAwake(context: Context, tag: String, timeoutMillis: Long): AutoCloseable? {
    val wakeLock = AndroidWakeLockSeam(context, tag = tag)
    wakeLock.acquire(timeoutMillis)
    return if (wakeLock.isHeld) AutoCloseable(wakeLock::release) else null
}
