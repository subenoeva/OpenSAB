package com.opensab.app.source.message

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.opensab.domain.message.SmsPartsVerdict
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.logging.Log
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Suspends until every part of the split message reports its sent broadcast, or the time runs out:
 * 10 s for a message the rider is watching, [SmsSender.GUARDED_RESULT_TIMEOUT_MILLIS] for a guarded
 * one, whose caller needs to know a failure from a doubt.
 */
class AndroidSmsSender(
    private val context: Context
) : SmsSender {

    override suspend fun send(recipientNumber: String, text: String): Boolean =
        dispatch(recipientNumber, text, SEND_TIMEOUT, tryCommit = { true }, onDispatchRejected = {}) == SmsSendResult.SENT

    override suspend fun send(
        recipientNumber: String,
        text: String,
        tryCommit: () -> Boolean,
        onDispatchRejected: () -> Unit,
    ): SmsSendResult = dispatch(
        recipientNumber,
        text,
        SmsSender.GUARDED_RESULT_TIMEOUT_MILLIS.milliseconds,
        tryCommit,
        onDispatchRejected,
    )

    private suspend fun dispatch(
        recipientNumber: String,
        text: String,
        timeout: Duration,
        tryCommit: () -> Boolean,
        onDispatchRejected: () -> Unit,
    ): SmsSendResult {
        if (recipientNumber.isBlank()) {
            Log.w("Cannot send SMS: blank recipient number")
            return SmsSendResult.FAILED
        }

        val telephonyManager = context.getSystemService(TelephonyManager::class.java)
        @Suppress("DEPRECATION")
        val isSmsCapable = telephonyManager?.isSmsCapable == true
        if (!isSmsCapable) {
            Log.w("Device is not SMS capable")
            return SmsSendResult.FAILED
        }

        val smsManager: SmsManager? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

        if (smsManager == null) {
            Log.w("No SmsManager available on this device")
            return SmsSendResult.FAILED
        }

        val action = "com.opensab.source.message.SMS_SENT_${UUID.randomUUID()}"
        val parts = smsManager.divideMessage(text)
        val expectedParts = if (parts.isEmpty()) 1 else parts.size

        val completed = AtomicBoolean(false)
        val verdict = SmsPartsVerdict(expectedParts)
        // Set before the platform call: from then on, not knowing is not the same as failing.
        var committed = false

        var isReceiverRegistered = false
        val continuationRef = AtomicReference<CancellableContinuation<SmsSendResult>?>(null)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val sent = resultCode == Activity.RESULT_OK
                if (!sent) Log.w("SMS part send failed with resultCode=%d", resultCode)
                verdict.onPart(intent?.getIntExtra(EXTRA_PART, 0) ?: 0, sent)?.let(::complete)
            }

            private fun complete(result: SmsSendResult) {
                if (completed.compareAndSet(false, true)) {
                    val cont = continuationRef.get()
                    if (cont != null && cont.isActive) {
                        cont.resume(result)
                    }
                }
            }
        }

        val receiverFlags = ContextCompat.RECEIVER_NOT_EXPORTED

        return try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(action),
                receiverFlags
            )
            isReceiverRegistered = true

            val sendResult = withTimeoutOrNull(timeout) {
                suspendCancellableCoroutine { continuation ->
                    continuationRef.set(continuation)

                    continuation.invokeOnCancellation {
                        completed.set(true)
                    }

                    fun canDispatch(): Boolean {
                        committed = continuation.isActive && tryCommit()
                        if (committed) return true
                        if (completed.compareAndSet(false, true)) continuation.resume(SmsSendResult.FAILED)
                        return false
                    }

                    try {
                        if (parts.size > 1) {
                            val sentIntents = ArrayList<PendingIntent>(parts.size)
                            for (i in parts.indices) {
                                sentIntents.add(
                                    PendingIntent.getBroadcast(
                                        context,
                                        i,
                                        Intent(action).setPackage(context.packageName).putExtra(EXTRA_PART, i),
                                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                                    )
                                )
                            }
                            if (!canDispatch()) return@suspendCancellableCoroutine
                            smsManager.sendMultipartTextMessage(
                                recipientNumber,
                                null,
                                parts,
                                sentIntents,
                                null
                            )
                        } else {
                            val singleText = if (parts.isEmpty()) text else parts[0]
                            val sentIntent = PendingIntent.getBroadcast(
                                context,
                                0,
                                Intent(action).setPackage(context.packageName),
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                            )
                            if (!canDispatch()) return@suspendCancellableCoroutine
                            smsManager.sendTextMessage(
                                recipientNumber,
                                null,
                                singleText,
                                sentIntent,
                                null
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SecurityException) {
                        if (committed) onDispatchRejected()
                        Log.w("SEND_SMS permission not granted: %s", e.javaClass.simpleName)
                        if (completed.compareAndSet(false, true)) {
                            if (continuation.isActive) {
                                continuation.resume(SmsSendResult.FAILED)
                            }
                        }
                    } catch (e: Exception) {
                        val rejected = e is IllegalArgumentException
                        if (committed && rejected) onDispatchRejected()
                        Log.e("Exception while initiating SMS send: %s", e.javaClass.simpleName)
                        if (completed.compareAndSet(false, true)) {
                            if (continuation.isActive) {
                                continuation.resume(
                                    if (committed && !rejected) SmsSendResult.UNCERTAIN else SmsSendResult.FAILED
                                )
                            }
                        }
                    }
                }
            }

            sendResult ?: run {
                Log.w("SMS send timed out after %d ms", timeout.inWholeMilliseconds)
                SmsSendResult.UNCERTAIN
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.w("SEND_SMS permission check failed: %s", e.javaClass.simpleName)
            if (committed) SmsSendResult.UNCERTAIN else SmsSendResult.FAILED
        } catch (e: Exception) {
            Log.e("Unexpected error during SMS send: %s", e.javaClass.simpleName)
            if (committed) SmsSendResult.UNCERTAIN else SmsSendResult.FAILED
        } finally {
            if (isReceiverRegistered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (e: Exception) {
                    Log.w(e, "Failed to unregister SMS broadcast receiver")
                }
            }
        }
    }

    companion object {
        private val SEND_TIMEOUT = 10.seconds
        private const val EXTRA_PART = "part"
    }
}
