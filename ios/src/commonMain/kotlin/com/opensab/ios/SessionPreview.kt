package com.opensab.ios

import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.LinkOpener
import com.opensab.sab.session.ReconnectPolicy
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionController
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionCommand
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.SessionPipeline
import com.opensab.sab.session.VehiclePresence
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.LinkPreparation
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenOwnership
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

enum class PreviewState { STOPPED, STARTING, HONDA, DISPLAY, STOPPING }

fun interface PreviewObserver {
    fun changed(state: PreviewState)
}

/**
 * Main-thread-only simulator facade. The shared controller creates and closes the real
 * SabSession. The synthetic link suspends before GATT, so the two screen events below
 * exercise ownership independently of a handshake and never imply a verified connection.
 */
class SessionPreview internal constructor(private val dispatcher: CoroutineDispatcher) {
    constructor() : this(Dispatchers.Main)

    private var observer: PreviewObserver? = null
    private var current = PreviewState.STOPPED
    private var owner: SabSessionController? = null
    private var screen = ScreenOwnership()
    private var carousel = PreviewMenu()

    /** Read in the state callback and after each accepted local press. */
    val menu: PreviewMenuPage? get() = carousel.page

    /** Changes only the simulated drawing. No session state callback or transport operation. */
    fun pressMenu(page: PreviewMenuPage, button: PreviewButton): Boolean = carousel.press(page, button)

    /** Single subscriber. Pass null before releasing a Swift observer. */
    fun observe(observer: PreviewObserver?) {
        this.observer = observer
        observer?.changed(current)
    }

    fun start() {
        if (current != PreviewState.STOPPED) return
        val controller = SabSessionController(
            previewPreparation(),
            LinkOpener {
                if (current == PreviewState.STARTING) publish(PreviewState.HONDA)
                awaitCancellation()
            },
            NoPipeline, emptyList(), dispatcher, null, ReconnectPolicy.NONE, VehiclePresence.Unknown, { false }
        )
        owner = controller
        publish(PreviewState.STARTING)
        if (owner === controller && current == PreviewState.STARTING) {
            controller.submit(SessionCommand.Start("preview", SessionOrigin.SCANNER, 1))
        }
    }

    fun grant() = mode(DashboardMode.SAB_MODE)
    fun releaseScreen() = mode(DashboardMode.HU_MODE)

    private fun mode(event: DashboardMode) {
        if (current != PreviewState.HONDA && current != PreviewState.DISPLAY) return
        screen = screen.onMode(event)
        carousel.update(screen.hold)
        publish(if (screen.hold.grant == ScreenGrant.CONFIRMED) PreviewState.DISPLAY else PreviewState.HONDA)
    }

    fun stop() {
        val controller = owner ?: return
        owner = null
        carousel = PreviewMenu()
        publish(PreviewState.STOPPING)
        CoroutineScope(dispatcher).launch {
            controller.shutdown()
            screen = ScreenOwnership()
            publish(PreviewState.STOPPED)
        }
    }

    private fun publish(next: PreviewState) {
        if (next == current) return
        current = next
        observer?.changed(next)
    }
}

internal expect fun previewPreparation(): LinkPreparation

private object NoPipeline : SessionPipeline {
    override suspend fun open(
        session: SabSession, transport: GattTransport, report: (ConnectionStep) -> Unit
    ): SabSessionState.Connected = error("The preview has no transport")
    override fun announceOpened(session: SabSession) = Unit
    override fun announceClosing(session: SabSession) = Unit
}
