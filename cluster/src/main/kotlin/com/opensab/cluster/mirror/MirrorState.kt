package com.opensab.cluster.mirror

import com.opensab.sab.protocol.projection.ActiveIndicator

/** Fate of the last frame written to the cluster. */
sealed interface MirrorDelivery {
    data object InFlight : MirrorDelivery
    data object Confirmed : MirrorDelivery

    /**
     * The BTU acknowledged the frame, but it was written on an assumed grant: the cluster never
     * said it handed the screen over and may still be showing its own.
     */
    data object HandoverUnconfirmed : MirrorDelivery
    data class Rejected(val status: Int, val errorPosition: Int?) : MirrorDelivery
    data object TimedOut : MirrorDelivery

    /** Never written: the cluster takes no pages. The mirror is the only place this one is seen. */
    data object IndicatorsOnly : MirrorDelivery
}

sealed interface MirrorState {

    /** No session, or the engine is stopped. */
    data object Idle : MirrorState

    /**
     * The cluster is in HU_MODE: the native tachometer owns the screen and no frame is being
     * emitted. [handoverPending] is true between a REQUEST_SAB_MODE and its verdict.
     *
     * [grantOverdue] is true once a wait for the 0x09 has run out. It says only that: the protocol
     * has no way to read why the cluster kept its screen, so what the UI hangs on it is a
     * suggestion and never a diagnosis.
     *
     * [refused] is true once the cluster turned a request down, and [unanswered] once one ended with no
     * answer: it could not be sent, or no receipt came back. Either goes with the next request.
     */
    data class ClusterOwnsScreen(
        val handoverPending: Boolean = false,
        val grantOverdue: Boolean = false,
        val refused: Boolean = false,
        val unanswered: Boolean = false
    ) : MirrorState

    /**
     * [renderToken] names this drawing and [mount] the page it is of, from when the page goes up until
     * another one covers it or the screen is lost. A notice over the page changes the first and not the
     * second. A button that has to outlive a redraw, but not a page change, is told by [mount].
     *
     * [strip] is what the cluster has confirmed in the band under the page, and changes neither.
     */
    data class Projecting(
        val page: MirrorPage,
        val popUp: MirrorPopUp? = null,
        val trail: List<String> = emptyList(),
        val indicators: Set<ActiveIndicator> = emptySet(),
        val delivery: MirrorDelivery = MirrorDelivery.InFlight,
        val renderToken: Long = 0,
        val mount: Any = Unit,
        val strip: MirrorStrip? = null
    ) : MirrorState
}
