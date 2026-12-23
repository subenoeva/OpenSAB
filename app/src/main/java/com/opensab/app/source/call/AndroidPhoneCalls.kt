package com.opensab.app.source.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.os.Build
import android.telecom.InCallService
import android.telecom.TelecomManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.opensab.domain.call.CallAudio
import com.opensab.domain.call.PhoneCalls
import com.opensab.logging.Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOf

/**
 * Answers and ends through Telecom, which opens no screen and works with the phone locked. Only the calls the
 * phone itself shows are Telecom's to act on: another app's call has nothing but its own buttons.
 */
class AndroidPhoneCalls(private val context: Context) : PhoneCalls {

    private val telecom: TelecomManager? = context.getSystemService(TelecomManager::class.java)
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)

    /** Which packages are a call screen of the system. It does not change while OpenSAB runs. */
    private val callScreens = ConcurrentHashMap<String, Boolean>()

    /**
     * Whether what [packageName] posts are calls of the phone: it is the phone app, or the call screen that
     * comes with the system, which on some phones is an app apart.
     */
    fun isOfThePhone(packageName: String): Boolean =
        telecom?.defaultDialerPackage == packageName || callScreens.getOrPut(packageName) { isCallScreen(packageName) }

    /**
     * Asked of Android and not of a list of names. The permission is only given to apps that come with the
     * system, and the service is the one Telecom shows calls through, so no app from a store can have both.
     */
    private fun isCallScreen(packageName: String): Boolean {
        val packages = context.packageManager
        val service = Intent(InCallService.SERVICE_INTERFACE).setPackage(packageName)
        return packages.checkPermission(CONTROL_CALLS, packageName) == PackageManager.PERMISSION_GRANTED &&
            packages.queryIntentServices(service, PackageManager.GET_META_DATA).any { it.showsCalls }
    }

    private val ResolveInfo.showsCalls: Boolean
        get() = serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
            serviceInfo.permission == Manifest.permission.BIND_INCALL_SERVICE &&
            serviceInfo.metaData?.getBoolean(TelecomManager.METADATA_IN_CALL_SERVICE_UI) == true

    override fun mayActOnCallsOf(packageName: String): Boolean = isOfThePhone(packageName) &&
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

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override fun endCall(): Boolean = try {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && telecom?.endCall() == true
    } catch (_: SecurityException) {
        Log.w("Not allowed to end the call")
        false
    }

    fun audioNow(): CallAudio = audioManager?.mode.toCallAudio()

    /** Before Android 12 there are no calls to show, and no way to be told either. */
    override val audio: Flow<CallAudio>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && audioManager != null) {
            Api31Impl.modesOf(audioManager)
        } else {
            flowOf(CallAudio.UNKNOWN)
        }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31Impl {
        fun modesOf(audioManager: AudioManager): Flow<CallAudio> = callbackFlow {
            val listener = AudioManager.OnModeChangedListener { trySend(it.toCallAudio()) }
            audioManager.addOnModeChangedListener(Runnable::run, listener)
            trySend(audioManager.mode.toCallAudio())
            awaitClose { audioManager.removeOnModeChangedListener(listener) }
        }.conflate()
    }

    private companion object {
        /** `Manifest.permission.CONTROL_INCALL_EXPERIENCE`, which is not in the public SDK. */
        const val CONTROL_CALLS = "android.permission.CONTROL_INCALL_EXPERIENCE"
    }
}

private fun Int?.toCallAudio(): CallAudio = when (this) {
    null -> CallAudio.UNKNOWN
    AudioManager.MODE_NORMAL -> CallAudio.NORMAL
    AudioManager.MODE_RINGTONE -> CallAudio.RINGTONE
    AudioManager.MODE_IN_CALL -> CallAudio.IN_CALL
    AudioManager.MODE_IN_COMMUNICATION -> CallAudio.COMMUNICATION
    else -> CallAudio.OTHER
}
