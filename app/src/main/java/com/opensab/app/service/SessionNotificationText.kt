package com.opensab.app.service

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/** What the notification of [SabConnectionService] says about the session. */
internal object SessionNotificationText {

    @StringRes
    fun of(state: SabSessionState, alertOngoing: Boolean): Int = ofMotorcycle(state)
        ?: if (alertOngoing) R.string.notification_crash_alert_text else R.string.notification_connecting_text

    /**
     * What to write as [states] go by: once per change, and nothing for a state the service already
     * words elsewhere. Those still count as a change, so a connection after them is written again.
     */
    fun changes(states: Flow<SabSessionState>): Flow<Int> =
        states.map(::ofMotorcycle).distinctUntilChanged().filterNotNull()

    @StringRes
    private fun ofMotorcycle(state: SabSessionState): Int? = when {
        state is SabSessionState.Connected -> R.string.notification_connected_text
        state is SabSessionState.Connecting && state.recovering -> R.string.notification_reconnecting_text
        else -> null
    }
}
