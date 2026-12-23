package com.opensab.domain.call

import com.opensab.logging.Log

/**
 * The three call controls, routed to the three handles the notification came with.
 *
 * `CallStyle` publishes `android.answerIntent` and `android.declineIntent` while the call rings and
 * `android.hangUpIntent` once it is up, all three as `PendingIntent`s of the dialer's own — so
 * answering from the handlebar is firing the very button the notification shade shows, with no
 * deprecated API and no translated action label anywhere on the path.
 *
 * `SELECT` answers, `@Back` rejects while ringing and hangs up once the call is up.
 *
 * The handle is a type parameter rather than `PendingIntent` outright, and that is not decoration.
 * `PendingIntent` is final, has no public constructor and its stubs throw, so with no mocking
 * library on the test classpath there would be no way to prove which handle each command routes
 * to. Production instantiates this with `PendingIntent`; the suite does it with something it can
 * tell apart.
 *
 * @param opensScreen whether firing a handle starts an activity: `PendingIntent.isActivity`.
 * @param send fires it, and is the one line no unit test covers.
 */
class PendingIntentCallCommands<T : Any>(
    private val answerIntent: T?,
    private val declineIntent: T?,
    private val hangUpIntent: T?,
    private val opensScreen: (T) -> Boolean = { false },
    private val send: (T) -> Unit
) : CallCommands {

    override fun answer() = fire(answerIntent, "answer")

    override val answerOpensScreen: Boolean get() = answerIntent?.let(opensScreen) == true

    override val canReject: Boolean get() = declineIntent != null

    override val canDisconnect: Boolean get() = hangUpIntent != null

    override val hasHandles: Boolean get() = handles.any { it != null }

    override fun reject() = fire(declineIntent, "reject")

    override fun disconnect() = fire(hangUpIntent, "disconnect")

    override fun hasSameHandlesAs(other: CallCommands): Boolean =
        other is PendingIntentCallCommands<*> && hasHandles && handles == other.handles

    private val handles: List<Any?> get() = listOf(answerIntent, declineIntent, hangUpIntent)

    private fun fire(intent: T?, name: String): Boolean {
        if (intent == null) {
            Log.w("No %s intent on the call notification", name)
            return false
        }
        Log.i("Firing the notification's %s intent", name)
        return try {
            send(intent)
            true
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w("Call notification command unavailable: %s", name)
            false
        }
    }
}
