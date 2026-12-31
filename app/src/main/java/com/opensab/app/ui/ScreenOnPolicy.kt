package com.opensab.app.ui

import com.opensab.domain.settings.AppSettings
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.hasMotorcycle

object ScreenOnPolicy {

    /**
     * Only the menu needs the phone awake: not another tab, and not without a motorcycle.
     */
    fun shouldKeepScreenOn(
        settings: AppSettings,
        sessionState: SabSessionState,
        menuInFront: Boolean,
    ): Boolean = settings.keepScreenOnWhileRiding && sessionState.hasMotorcycle && menuInFront

    fun showWhenLocked(settings: AppSettings): Boolean = settings.showOnLockScreen
}
