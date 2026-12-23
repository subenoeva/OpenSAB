package com.opensab.app.source.message

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.opensab.logging.Log

/**
 * What the phone knows about its SIMs. Any of these may throw, on a version or a make that wants a
 * permission nobody gave. Android also hides its own errors behind an invalid id, so the questions
 * that decide something are asked in two ways.
 */
internal interface SimQueries {
    /** The SIM fixed for each use, or a negative id where the rider left it at "ask every time". */
    fun forSms(): Int

    /** The same, told by the SMS service: the one fixed, or the only one there is. */
    fun preferredForSms(): Int
    fun forCalls(): Int
    fun forData(): Int

    /** Every SIM in use, in slot order. */
    fun inUse(): List<Int>

    /** Asked about one SIM, apart from the list. */
    fun isInUse(id: Int): Boolean
}

/**
 * The SIM a message leaves from when it is certain that none is fixed for SMS, or `null` to leave it to
 * Android: **any doubt is `null`**, because the wrong line may be one that sends no SMS.
 *
 * With two SIMs and no choice made, Android asks on the screen. From the background it cannot ask, so
 * it rejects the message; and nobody answers a phone that is in a pocket.
 *
 * Once it is certain that none is fixed, another of the rider's own SIMs is better than an SOS that is
 * not sent: that is why a preference for calls or data that cannot be read passes on to the next.
 */
internal fun SimQueries.simToName(): Int? {
    fun <T> ask(query: () -> T): T? = try {
        query()
    } catch (e: Exception) {
        Log.d("A SIM query was refused (%s)", e.javaClass.simpleName)
        null
    }

    val isNoneFixed = listOf(::forSms, ::preferredForSms).all { query -> ask(query)?.let { it < 0 } == true }
    if (!isNoneFixed) return null

    val inUse = ask(::inUse).orEmpty().filter { it >= 0 }
    val preferred = listOf(::forCalls, ::forData).mapNotNull { ask(it) }.filter { it >= 0 }
    for (id in preferred + inUse) {
        val isListed = id in inUse
        if (ask { isInUse(id) } != isListed) return null
        if (isListed) return id
    }
    return null
}

/**
 * None of these needs a permission. Whether a SIM can send SMS does: it is only in the details of the
 * subscription, behind `READ_PHONE_STATE`.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class AndroidSimQueries(private val context: Context) : SimQueries {
    override fun forSms(): Int = SubscriptionManager.getDefaultSmsSubscriptionId()
    override fun preferredForSms(): Int = SmsManager.getDefaultSmsSubscriptionId()
    override fun forCalls(): Int = SubscriptionManager.getDefaultVoiceSubscriptionId()
    override fun forData(): Int = SubscriptionManager.getDefaultDataSubscriptionId()

    @Suppress("DEPRECATION")
    override fun inUse(): List<Int> {
        val sims = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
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

    override fun isInUse(id: Int): Boolean = SubscriptionManager.getSlotIndex(id) >= 0
}

/**
 * Read again for every message: the SIM may have changed since the last one. Before Android 10 the SIMs
 * in use cannot be told without a permission, so it is always the default.
 */
internal fun Context.smsManagerForNextMessage(): SmsManager? {
    val default: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(SmsManager::class.java)
    } else {
        @Suppress("DEPRECATION")
        SmsManager.getDefault()
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return default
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
