package com.opensab.app.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionOrigin

/**
 * The single door into a session: the scanner, the dashboard and the ACL
 * receiver all go through this, never [com.opensab.sab.session.SabSessionController] directly.
 */
interface SessionLauncher {
    /** [attempt] is what the states of this attempt will carry, for a screen that follows it. */
    fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId? = null)

    /** Asks for a session only if nobody has given an order in this process yet. */
    fun startIfFirst(macAddress: String, origin: SessionOrigin) = start(macAddress, origin)

    /** With [confirmedFor], only that session ends, and not while an alert is up. */
    fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId? = null)

    /** Gives up on the lost link of [attempt]. Does nothing if it came back meanwhile, nor while an alert is up. */
    fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId)
}

class AndroidSessionLauncher(private val context: Context) : SessionLauncher {

    override fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?) =
        start(macAddress, origin, attempt, onlyIfFirst = false)

    override fun startIfFirst(macAddress: String, origin: SessionOrigin) =
        start(macAddress, origin, attempt = null, onlyIfFirst = true)

    private fun start(macAddress: String, origin: SessionOrigin, attempt: SessionAttemptId?, onlyIfFirst: Boolean) {
        val intent = Intent(context, SabConnectionService::class.java).apply {
            action = SabConnectionService.ACTION_START_CONNECT
            putExtra(SabConnectionService.EXTRA_MAC_ADDRESS, macAddress)
            putExtra(SabConnectionService.EXTRA_ORIGIN, origin.name)
            putExtra(SabConnectionService.EXTRA_ATTEMPT, attempt?.value)
            putExtra(SabConnectionService.EXTRA_ONLY_IF_FIRST, onlyIfFirst)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    override fun stop(origin: SessionOrigin, confirmedFor: SessionAttemptId?) {
        val intent = Intent(context, SabConnectionService::class.java).apply {
            action = SabConnectionService.ACTION_DISCONNECT
            putExtra(SabConnectionService.EXTRA_ORIGIN, origin.name)
            putExtra(SabConnectionService.EXTRA_ATTEMPT, confirmedFor?.value)
        }
        context.startService(intent)
    }

    override fun stopRecovering(origin: SessionOrigin, attempt: SessionAttemptId) {
        val intent = Intent(context, SabConnectionService::class.java).apply {
            action = SabConnectionService.ACTION_STOP_RECOVERING
            putExtra(SabConnectionService.EXTRA_ORIGIN, origin.name)
            putExtra(SabConnectionService.EXTRA_ATTEMPT, attempt.value)
        }
        context.startService(intent)
    }
}
