package com.opensab.app.ui

import com.opensab.domain.settings.AppSettings
import com.opensab.sab.session.SabSessionState

object ScreenOnPolicy {

    /**
     * It is riding mode that needs the phone awake. While [ridingOffered] is false nobody can open it, so
     * the setting goes on meaning what it always has: the link and the app in front are enough.
     */
    fun shouldKeepScreenOn(
        settings: AppSettings,
        sessionState: SabSessionState,
        ridingVisible: Boolean,
        ridingOffered: Boolean,
    ): Boolean = settings.keepScreenOnWhileRiding && sessionState is SabSessionState.Connected && (ridingVisible || !ridingOffered)

    fun showWhenLocked(settings: AppSettings): Boolean = settings.showOnLockScreen
}
