package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorPage
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.flow.Flow

/**
 * What a page does with its internal state when it is resumed after being covered by another page
 * or by an interruption.
 */
enum class ResumeBehavior {
    /** Keeps the previous internal state, e.g. the cursor position of a list. */
    RETAIN,

    /** Rebuilds the page from scratch. */
    DISCARD
}

/**
 * A single screen of the projection engine: it renders itself as a frame and translates handlebar
 * presses into navigation actions.
 */
interface PageProvider {

    /** Stable identifier used in logs and in stack diagnostics. */
    val name: String

    val onResumeBehavior: ResumeBehavior

    fun render(requestId: Int): ProjectionFrame

    /**
     * What [functionId] does, decided on the state the page holds **now**, which the cluster may not
     * be showing yet: a frame takes time to be accepted and can be rejected.
     *
     * A page does not check that itself. If the press sends, calls, opens or otherwise commits the
     * rider to what they read, its action in [mirror] says so (`MirrorAction.commits`), and then the engine only
     * calls this once the cluster has accepted what [render] returns. That needs [render] to depend
     * on nothing but the state of the page.
     */
    fun onInput(functionId: FunctionId): NavigationAction

    /**
     * The rider touched entry [index] of the [com.opensab.cluster.mirror.MirrorContent.Items] this
     * page last mirrored. It puts the cursor there and nothing else: opening, calling or sending
     * still takes the press of its own that it takes on the handlebar, so one clumsy touch cannot
     * do any of them.
     *
     * One touch is at most one frame. A page that redraws by itself when its cursor moves returns
     * [NavigationAction.None], exactly as its [onInput] does.
     *
     * Only a page that mirrors a list has anything to resolve, hence the default. The contract
     * harness holds every page that does mirror one to answering here.
     */
    fun onItemSelected(index: Int): NavigationAction = NavigationAction.None

    /**
     * Semantic twin of [render] for the in-app mirror. Built from the same state, at the same
     * instant, by the same instance: the mirror and the projected frame can never disagree.
     *
     * Deliberately without a default implementation: a page that forgets it does not compile, and a
     * page the mirror cannot reach is a function the rider has on the handlebar and not on the
     * phone.
     */
    fun mirror(): MirrorPage

    val invalidations: Flow<Unit>

    /**
     * Whether what the page was about is finished and only its withdrawal is left. The engine draws
     * nothing for it any more: the page that comes next would follow within milliseconds, and the dash
     * may not paint it.
     */
    val isOver: Boolean get() = false

    /** Whether the next turn stays off the band under this page: see [com.opensab.cluster.nav.NavigationStrip]. */
    val hidesNavigationStrip: Boolean get() = false

    /** The idle strips that would repeat what this page shows, or get in its way. */
    val hidesIdleStrips: Set<PopUpFunction> get() = emptySet()
}
