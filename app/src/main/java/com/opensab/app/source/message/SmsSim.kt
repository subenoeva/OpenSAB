package com.opensab.app.source.message

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.opensab.logging.Log

/**
 * What the phone knows about its SIMs. Any of these may throw, on a version or a make that wants a
 * permission nobody gave: whoever asks takes that as no answer.
 */
internal interface SimQueries {
    /** The SIM fixed for each use, or a negative id where the rider left it at "ask every time". */
    fun forSms(): Int
    fun forCalls(): Int
    fun forData(): Int

    /** Every SIM in use, in slot order. */
    fun inUse(): List<Int>

    /** A fixed SIM may be one that was taken out since. */
    fun isInUse(id: Int): Boolean
}

/**
 * The SIM a message leaves from when none is fixed for SMS, or `null` to leave it to Android.
 *
 * With two SIMs and no choice made, Android asks on the screen. From the background it cannot ask, so
 * it rejects the message; and nobody answers a phone that is in a pocket.
 */
internal fun SimQueries.simToName(): Int? {
    fun <T> ask(query: () -> T): T? = try {
        query()
    } catch (e: Exception) {
        Log.d("A SIM query was refused (%s)", e.javaClass.simpleName)
        null
    }

    fun usable(id: Int?): Boolean = id != null && id >= 0 && ask { isInUse(id) } != false

    if (usable(ask(::forSms))) return null
    return sequenceOf(::forCalls, ::forData).map { ask(it) }.firstOrNull(::usable)
        ?: ask(::inUse)?.firstOrNull(::usable)
}

/** None of these needs a permission from Android 10 on. Before that, only [inUse] does. */
internal class AndroidSimQueries(private val context: Context) : SimQueries {
    override fun forSms(): Int = SubscriptionManager.getDefaultSmsSubscriptionId()
    override fun forCalls(): Int = SubscriptionManager.getDefaultVoiceSubscriptionId()
    override fun forData(): Int = SubscriptionManager.getDefaultDataSubscriptionId()

    @Suppress("DEPRECATION")
    override fun inUse(): List<Int> {
        val sims = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return subscriptionsBefore10(sims)
        val phone = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()
        val slots = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) phone.activeModemCount else phone.phoneCount
        return (0 until slots).flatMap { slot ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                listOf(SubscriptionManager.getSubscriptionId(slot))
            } else {
                sims.getSubscriptionIds(slot)?.toList().orEmpty()
            }
        }
    }

    /** Wants `READ_PHONE_STATE`, which the app does not ask for: refused or empty, and the SIM is left to Android. */
    @SuppressLint("MissingPermission")
    private fun subscriptionsBefore10(sims: SubscriptionManager): List<Int> =
        sims.activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }

    override fun isInUse(id: Int): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || SubscriptionManager.getSlotIndex(id) >= 0
}

/** Read again for every message: the SIM may have changed since the last one. */
internal fun Context.smsManagerForNextMessage(): SmsManager? {
    val default: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(SmsManager::class.java)
    } else {
        @Suppress("DEPRECATION")
        SmsManager.getDefault()
    }
    val sim = AndroidSimQueries(this).simToName() ?: return default
    return try {
        val named = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            default?.createForSubscriptionId(sim)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getSmsManagerForSubscriptionId(sim)
        }
        Log.i("No SIM is fixed for SMS: naming one for this message")
        named
    } catch (e: Exception) {
        Log.w("The SIM for SMS could not be named (%s)", e.javaClass.simpleName)
        default
    }
}
