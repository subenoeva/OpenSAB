package com.opensab.app.source.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.opensab.domain.call.RingingCallAnswerer
import com.opensab.logging.Log

/**
 * Answers through Telecom, which opens no screen and works with the phone locked. Only the calls the
 * default phone app shows are Telecom's to answer: another app's call has nothing but its own button.
 */
class AndroidRingingCallAnswerer(private val context: Context) : RingingCallAnswerer {

    private val telecom: TelecomManager? = context.getSystemService(TelecomManager::class.java)

    override fun canAnswerCallsOf(packageName: String): Boolean =
        telecom?.defaultDialerPackage == packageName &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

    /** Deprecated in favour of being the phone app, which OpenSAB is not. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override fun answerRingingCall(): Boolean = try {
        telecom?.acceptRingingCall()
        telecom != null
    } catch (_: SecurityException) {
        Log.w("Not allowed to answer the ringing call")
        false
    }
}
