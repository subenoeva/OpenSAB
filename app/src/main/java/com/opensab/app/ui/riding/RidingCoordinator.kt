package com.opensab.app.ui.riding

import com.opensab.app.ui.dashboard.isInterruption
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether riding mode is on screen, and **the one chance per session it has to open by itself**: the
 * first page the motorcycle confirms it shows. It lives as long as the process, because a session does
 * not need a screen: a chance that comes with the app away is used up then, not kept for its return.
 *
 * Everything but [run] is for the main thread, and [run] has to be collected there.
 */
@Singleton
class RidingCoordinator internal constructor(
    private val sabSessions: SabSessions,
    private val projectionMirror: ProjectionMirror,
    private val settingsRepository: SettingsRepository,
    private val crashAlertController: CrashAlertController,
    private val offered: Boolean,
) {
    @Inject
    constructor(
        sabSessions: SabSessions,
        projectionMirror: ProjectionMirror,
        settingsRepository: SettingsRepository,
        crashAlertController: CrashAlertController,
    ) : this(sabSessions, projectionMirror, settingsRepository, crashAlertController, RidingModeAccess.isOffered)

    /** The app in front, which knows what it is showing. */
    fun interface Host {
        /** Opens riding mode, or does nothing if anything is in the way. It is not asked again. */
        fun openIfClear()
    }

    private val process = UUID.randomUUID().toString()
    private var sessionEnded = false
    private var used = false
    private var front: Host? = null
    private var shownBy: Any? = null

    private val _isRidingVisible = MutableStateFlow(false)
    val isRidingVisible: StateFlow<Boolean> = _isRidingVisible.asStateFlow()

    private val _sessionMark = MutableStateFlow<String?>(null)

    /** Not null while there is a session. A screen keeps it for [resumeFrom]. */
    val sessionMark: StateFlow<String?> = _sessionMark.asStateFlow()

    /**
     * [mark] is what a restored screen kept. If the process died in the middle of a session, the first
     * one of this process is that one coming back, and gets no chance: what the screen kept is from when it
     * stopped, so it cannot tell whether there was one since.
     */
    fun resumeFrom(mark: String?) {
        if (mark != null && mark != process && !sessionEnded) {
            used = true
            _sessionMark.value = process
        }
    }

    fun onFront(host: Host) {
        front = host
    }

    /** Only if it is still [host]: another activity may have come to the front first. */
    fun onBehind(host: Host) {
        if (front === host) front = null
    }

    fun show(screen: Any, riding: Boolean) {
        shownBy = screen
        _isRidingVisible.value = riding
    }

    fun hide(screen: Any) {
        if (shownBy !== screen) return
        shownBy = null
        _isRidingVisible.value = false
    }

    suspend fun run() {
        var live = false
        combine(
            sabSessions.state.map { it is SabSessionState.Connected }.distinctUntilChanged(),
            projectionMirror.state.map { it.confirmed() }.distinctUntilChanged(),
            settingsRepository.settingsFlow.map { it.autoOpenRiding }.distinctUntilChanged(),
            ::Triple,
        ).collect { (connected, shown, wanted) ->
            if (!connected) {
                if (live) {
                    live = false
                    sessionEnded = true
                    used = false
                    _sessionMark.value = null
                }
                return@collect
            }
            live = true
            _sessionMark.value = process
            if (shown == null || used) return@collect
            used = true
            if (offered && wanted && !shown.interrupts && crashAlertController.state.value is CrashAlertState.Idle) front?.openIfClear()
        }
    }
}

/** A page the motorcycle confirms it shows. */
private data class Shown(val interrupts: Boolean)

private fun MirrorState.confirmed(): Shown? = (this as? MirrorState.Projecting)?.takeIf { it.delivery == MirrorDelivery.Confirmed }
    ?.let { Shown(interrupts = isInterruption || it.popUp != null || it.page.content is MirrorContent.Message || it.page.isGarage) }

/** The notice of a door nearby has no content of its own: it is told by what its button does. */
private val MirrorPage.isGarage: Boolean get() = actions.any { it.purpose is MirrorPurpose.TriggerGarage }
