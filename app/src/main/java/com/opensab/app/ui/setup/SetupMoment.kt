package com.opensab.app.ui.setup

import android.content.Context
import android.media.AudioManager
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallManager
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Whether the setup assistant may come up by itself now. */
fun interface SetupMoment {
    fun isQuiet(): Boolean
}

class LiveSetupMoment @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SabSessions,
    private val calls: CallManager,
    private val crash: CrashAlertController,
) : SetupMoment {

    override fun isQuiet(): Boolean = isQuiet(
        session = sessions.state.value,
        alert = crash.state.value,
        call = calls.activeCall.value,
        // The phone's own calls are only known with access to the notifications, which a new phone has not given.
        audioMode = context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL,
    )

    companion object {
        /** With no motorcycle nor one on its way, no crash alert and no call. */
        internal fun isQuiet(session: SabSessionState, alert: CrashAlertState, call: CallInfo?, audioMode: Int): Boolean =
            (session is SabSessionState.Disconnected || session is SabSessionState.Error) &&
                alert is CrashAlertState.Idle && call == null && audioMode == AudioManager.MODE_NORMAL
    }
}
