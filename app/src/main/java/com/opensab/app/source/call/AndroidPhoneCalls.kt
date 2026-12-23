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
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.opensab.domain.call.LineState
import com.opensab.domain.call.PhoneCalls
import com.opensab.domain.call.PhoneLines
import com.opensab.logging.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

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
     * Asked of Android rather than of a list of names. The permission is only given to apps that come with the
     * system, and the service is the one Telecom shows calls through, so no app from a store can have both.
     * One seen to post the calls of its phones needs only to have come with the system.
     */
    private fun isCallScreen(packageName: String): Boolean {
        val packages = context.packageManager
        if (packageName in KNOWN_CALL_SCREENS) return packages.isOfTheSystem(packageName)
        val service = Intent(InCallService.SERVICE_INTERFACE).setPackage(packageName)
        return packages.checkPermission(CONTROL_CALLS, packageName) == PackageManager.PERMISSION_GRANTED &&
            packages.queryIntentServices(service, PackageManager.GET_META_DATA).any { it.showsCalls }
    }

    private fun PackageManager.isOfTheSystem(packageName: String): Boolean = try {
        getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private val ResolveInfo.showsCalls: Boolean
        get() = serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
            serviceInfo.permission == Manifest.permission.BIND_INCALL_SERVICE &&
            serviceInfo.metaData?.getBoolean(TelecomManager.METADATA_IN_CALL_SERVICE_UI) == true

    override val mayAct: Boolean get() = isGranted(Manifest.permission.ANSWER_PHONE_CALLS)

    override fun mayActOnCallsOf(packageName: String): Boolean = isOfThePhone(packageName) && mayAct

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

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

    /** The audio mode, by its name in `AudioManager`. It rings with it, unless in silence, and talks with it. */
    fun audioNow(): String = when (val mode = audioManager?.mode) {
        AudioManager.MODE_NORMAL -> "normal"
        AudioManager.MODE_RINGTONE -> "ringtone"
        AudioManager.MODE_IN_CALL -> "in_call"
        AudioManager.MODE_IN_COMMUNICATION -> "in_communication"
        else -> mode.toString()
    }

    /** Before Android 12 there are no calls on the dash at all. */
    override val lines: Flow<PhoneLines?>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31Impl.linesOf(context, ::mayRead) else flowOf(null)

    override fun linesNow(): PhoneLines? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mayRead()) Api31Impl.read(context) else null

    private fun mayRead(): Boolean = isGranted(Manifest.permission.READ_PHONE_STATE)

    /** Each SIM is asked on its own: what the system says for them all counts the calls of other apps too. */
    @RequiresApi(Build.VERSION_CODES.S)
    @SuppressLint("MissingPermission")
    private object Api31Impl {

        fun linesOf(context: Context, mayRead: () -> Boolean): Flow<PhoneLines?> = callbackFlow {
            if (!mayRead()) {
                send(null)
                // Granting it tells nobody. It is asked for with the motorcycle connected too.
                while (!mayRead()) delay(PERMISSION_CHECK)
            }
            val telephony = context.getSystemService(TelephonyManager::class.java)
            val subscriptions = context.getSystemService(SubscriptionManager::class.java)
            if (telephony == null || subscriptions == null) {
                send(null)
                awaitClose()
                return@callbackFlow
            }
            // One thread, so that the lines are told in the order they changed.
            val lineThread = Executors.newSingleThreadExecutor()
            // What the system still had on its way when this stopped has nowhere to go. Whatever fails here,
            // the notifications go on telling the calls.
            val thread = Executor { step ->
                val guarded = Runnable {
                    try {
                        step.run()
                    } catch (e: Exception) {
                        Log.w("The lines of the phone cannot be followed (%s)", e.javaClass.simpleName)
                        trySend(null)
                    }
                }
                if (!lineThread.isShutdown) runCatching { lineThread.execute(guarded) }
            }
            val listeners = mutableMapOf<Int, LineListener>()
            // Until the SIMs are known, that there are none means nothing.
            var knowsSims = false

            fun tell() {
                val device = listeners[DEVICE]?.state
                val sims = listeners.filterKeys { it != DEVICE }.values.map { it.state }
                when {
                    !knowsSims -> Unit
                    sims.isEmpty() -> trySend(null)
                    device != null && null !in sims -> trySend(PhoneLines(device, sims.filterNotNull()))
                }
            }

            fun listen(id: Int, to: TelephonyManager) {
                val listener = LineListener(to, ::tell)
                listeners[id] = listener
                to.registerTelephonyCallback(thread, listener)
            }

            // Android 14 only lets it be made in a thread with a looper, and closes the app otherwise.
            val sims = withContext(Dispatchers.Main) {
                object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        val now = try {
                            subscriptions.activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }.toSet()
                        } catch (_: SecurityException) {
                            emptySet()
                        }
                        knowsSims = true
                        (listeners.keys - now - DEVICE).forEach { gone -> listeners.remove(gone)?.stop() }
                        (now - listeners.keys).forEach { listen(it, telephony.createForSubscriptionId(it)) }
                        tell()
                    }
                }
            }
            thread.execute {
                listen(DEVICE, telephony)
                subscriptions.addOnSubscriptionsChangedListener(thread, sims)
            }
            awaitClose {
                subscriptions.removeOnSubscriptionsChangedListener(sims)
                thread.execute { listeners.values.forEach { it.stop() } }
                lineThread.shutdown()
            }
        }.buffer(Channel.UNLIMITED)

        fun read(context: Context): PhoneLines? = try {
            val telephony = context.getSystemService(TelephonyManager::class.java)
            val sims = context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
                .map { telephony.createForSubscriptionId(it.subscriptionId).callStateForSubscription.toLine() }
            @Suppress("DEPRECATION")
            if (sims.isEmpty()) null else PhoneLines(telephony.callState.toLine(), sims)
        } catch (e: Exception) {
            Log.w("The lines of the phone cannot be read (%s)", e.javaClass.simpleName)
            null
        }

        private class LineListener(private val telephony: TelephonyManager, private val onChange: () -> Unit) :
            TelephonyCallback(), TelephonyCallback.CallStateListener {

            var state: LineState? = null
                private set

            override fun onCallStateChanged(state: Int) {
                this.state = state.toLine()
                onChange()
            }

            fun stop() = telephony.unregisterTelephonyCallback(this)
        }

        private fun Int.toLine(): LineState = when (this) {
            TelephonyManager.CALL_STATE_RINGING -> LineState.RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> LineState.UP
            else -> LineState.IDLE
        }

        /** The listener of every line together. No SIM has a negative number. */
        private const val DEVICE = -1
        private val PERMISSION_CHECK = 5.seconds
    }

    private companion object {
        val KNOWN_CALL_SCREENS = setOf("com.samsung.android.incallui")

        /** `Manifest.permission.CONTROL_INCALL_EXPERIENCE`, which is not in the public SDK. */
        const val CONTROL_CALLS = "android.permission.CONTROL_INCALL_EXPERIENCE"
    }
}
