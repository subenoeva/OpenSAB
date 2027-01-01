package com.opensab.cluster.mirror

import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.UnsupportedByClusterException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

/**
 * Sole owner of the mirrored state.
 *
 * Lives apart from `BaseStateManager` so that `DashboardViewModel` can inject it alone without
 * dragging the whole engine into the UI layer.
 *
 * One rule governs every method here: **only [publishPage] mounts a page.** The other publishers
 * describe a page already on
 * screen, so on any other state they are dropped instead of promoting the mirror into a
 * `Projecting` the cluster never reached.
 */
class ProjectionMirror {
    private val renders = java.util.concurrent.atomic.AtomicLong()

    /** The drawing [publishPage] last named: the one a delivery is about, whatever came over it since. */
    @Volatile
    private var pageToken = 0L

    /** The last drawings of the page that is up, the newest at the end. See [drawing]. */
    private val drawings = MutableStateFlow<List<MirrorState.Projecting>>(emptyList())

    private val _state = MutableStateFlow<MirrorState>(MirrorState.Idle)
    val state: StateFlow<MirrorState> = _state.asStateFlow()

    /**
     * The status bar as last published, kept while no page is mounted: the BTU gets the mask whoever
     * owns the screen, so the first page mounts with what the cluster already shows.
     */
    @Volatile
    private var latestIndicators: Set<ActiveIndicator> = emptySet()

    /**
     * What was drawn under the finger of a touch made on [renderToken], which need not be the last
     * drawing: a page draws itself again for a new artist or a shorter distance, and that is no reason
     * to lose the touch. Whoever acts on it has to check that it is still about the same thing.
     *
     * Null for a drawing of another page, from before the screen was lost or a notice came or went, or
     * older than the last [REMEMBERED_DRAWINGS].
     */
    fun drawing(renderToken: Long?): MirrorState.Projecting? {
        val current = _state.value as? MirrorState.Projecting ?: return null
        if (current.renderToken == renderToken) return current
        return drawings.value.find { it.renderToken == renderToken && it.mount === current.mount }
    }

    /**
     * The native tachometer owns the screen.
     *
     * Says **where the screen is**, not whether a request was answered: an outstanding
     * [markHandoverRequested] survives, because a re-delivery of the current mode is not a verdict.
     * Coming from anywhere else there is no request in flight to preserve — a transition from
     * `Projecting` means the cluster took the screen back — so the flag starts down.
     */
    fun publishClusterOwnsScreen() {
        drawings.value = emptyList()
        _state.update { current ->
            current as? MirrorState.ClusterOwnsScreen ?: MirrorState.ClusterOwnsScreen(handoverPending = false)
        }
    }

    /**
     * Nobody waits for the request any more, because it was cancelled or its session closed. The button
     * goes back to the rider with nothing to explain.
     */
    fun clearPendingHandover() {
        _state.update { current ->
            if (current is MirrorState.ClusterOwnsScreen && current.handoverPending) {
                current.copy(handoverPending = false)
            } else {
                current
            }
        }
    }

    /**
     * The cluster turned the request down: the button goes back to the rider, with [MirrorState.ClusterOwnsScreen.refused]
     * to say so. Dropped anywhere else, for the same reason as [publishGrantOverdue].
     */
    fun publishHandoverDenied() {
        _state.update { if (it is MirrorState.ClusterOwnsScreen) MirrorState.ClusterOwnsScreen(refused = true) else it }
    }

    /** As [publishHandoverDenied], for a request nobody answered: what the cluster decided is not known. */
    fun publishHandoverUnanswered() {
        _state.update { if (it is MirrorState.ClusterOwnsScreen) MirrorState.ClusterOwnsScreen(unanswered = true) else it }
    }

    /**
     * The wait for the 0x09 ran out, as told by `SabModeWatchdog`: the button goes back to the
     * rider and [MirrorState.ClusterOwnsScreen.grantOverdue] goes up. Only meaningful while the
     * cluster owns the screen; anywhere else it is dropped, so a late verdict neither mounts a
     * tachometer on an idle mirror nor unmounts a page.
     */
    fun publishGrantOverdue() {
        _state.update { current ->
            if (current is MirrorState.ClusterOwnsScreen) {
                MirrorState.ClusterOwnsScreen(handoverPending = false, grantOverdue = true)
            } else {
                Log.d("Mirror overdue grant dropped: the cluster does not own the screen (state is %s)", current::class.simpleName)
                current
            }
        }
    }

    /**
     * A REQUEST_SAB_MODE is out and its verdict has not come back, so the UI disables the handover
     * button. Only meaningful while the cluster owns the screen: there is nothing outstanding to
     * wait for when the mirror is idle or already projecting.
     */
    fun markHandoverRequested() {
        _state.update { current ->
            if (current is MirrorState.ClusterOwnsScreen) {
                MirrorState.ClusterOwnsScreen(handoverPending = true)
            } else {
                current
            }
        }
    }

    /**
     * Mounts [page] with its navigation [trail]. The delivery resets to
     * [MirrorDelivery.InFlight] — a fresh frame is unacknowledged until the cluster answers — while
     * the indicators, the popup and the strip carry over: none of them is torn down by projecting a page, and
     * the engine re-projects with the popup already taken down. For [mount] see
     * [MirrorState.Projecting].
     */
    fun publishPage(page: MirrorPage, trail: List<String>, mount: Any = Unit): Long {
        val token = renders.incrementAndGet()
        pageToken = token
        val drawn = _state.updateAndGet { current ->
            val previous = current as? MirrorState.Projecting
            MirrorState.Projecting(
                page = page,
                popUp = previous?.popUp,
                trail = trail,
                indicators = previous?.indicators ?: latestIndicators,
                delivery = MirrorDelivery.InFlight,
                renderToken = token,
                mount = mount,
                strip = previous?.strip
            )
        } as MirrorState.Projecting
        drawings.update { before -> (before.filter { it.mount === mount } + drawn).takeLast(REMEMBERED_DRAWINGS) }
        return token
    }

    /** Fate of the frame written for the page currently mounted. */
    fun publishDelivery(renderToken: Long, delivery: MirrorDelivery) = updateProjecting("delivery") {
        if (pageToken == renderToken) it.copy(delivery = delivery) else it
    }

    /**
     * Raises a popup over the page, or drops it with `null`. It is another drawing, so a touch
     * made on what was there before does not pass for one made on this.
     */
    fun publishPopUp(popUp: MirrorPopUp?) {
        val token = renders.incrementAndGet()
        updateProjecting("popup") { it.copy(popUp = popUp, renderToken = token) }
        drawings.value = listOfNotNull(_state.value as? MirrorState.Projecting)
    }

    /** What is in the band under the page, or null. Nobody can touch it, so the drawing is the one it was. */
    fun publishStrip(strip: MirrorStrip?) = updateProjecting("strip") { it.copy(strip = strip) }

    /** Replaces the whole status bar set; the cluster carries the mask as one field, not per bit. */
    fun publishIndicators(indicators: Set<ActiveIndicator>) {
        latestIndicators = indicators
        updateProjecting("indicators") { it.copy(indicators = indicators) }
    }

    /** No session, or the engine stopped. */
    fun clear() {
        latestIndicators = emptySet()
        drawings.value = emptyList()
        _state.value = MirrorState.Idle
    }

    private inline fun updateProjecting(
        what: String,
        crossinline change: (MirrorState.Projecting) -> MirrorState.Projecting
    ) {
        _state.update { current ->
            if (current is MirrorState.Projecting) {
                change(current)
            } else {
                Log.d("Mirror %s dropped: no page is mounted (state is %s)", what, current::class.simpleName)
                current
            }
        }
    }

    private companion object {
        /** A touch gets here in well under a second, and no page draws itself this often in one. */
        const val REMEMBERED_DRAWINGS = 16
    }
}

/**
 * Translates what `ScreenProjector.updateBaseScreen` returned into what the rider is shown about it.
 *
 * No silent default: anything the write path can throw beyond the projection failures is a
 * frame the cluster never acknowledged, which is exactly what [MirrorDelivery.TimedOut] means to
 * the rider — but it is logged rather than absorbed, because it is a case nobody enumerated.
 *
 * @param handoverConfirmed false when the frame went out on an assumed grant. A Receipt then proves
 *   the BTU took the bytes and nothing about the screen; a failure is a failure either way.
 */
internal fun mirrorDeliveryOf(result: Result<*>, handoverConfirmed: Boolean = true): MirrorDelivery {
    val error = result.exceptionOrNull()
        ?: return if (handoverConfirmed) MirrorDelivery.Confirmed else MirrorDelivery.HandoverUnconfirmed
    return when (error) {
        is ProjectionRejectedException -> MirrorDelivery.Rejected(error.status, error.errorPosition)
        is ProjectionTimeoutException -> MirrorDelivery.TimedOut
        is UnsupportedByClusterException -> MirrorDelivery.IndicatorsOnly
        else -> {
            Log.w(error, "Frame write failed in a way the mirror has no state for")
            MirrorDelivery.TimedOut
        }
    }
}
