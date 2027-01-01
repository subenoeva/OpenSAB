package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.CallsShown
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorDeliveryOf
import com.opensab.cluster.nav.NavigationStrip
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ControlPointExclusiveHoldException
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The dialler may take a second and a half to say that a call has been answered, and the rider presses
 * again meanwhile. That second press must not hang it up.
 */
val HANG_UP_GUARD: Duration = 1500.milliseconds

/**
 * Main loop of the projection engine: it mounts the root page when the cluster hands over the
 * screen, dispatches handlebar presses to the active page and writes the resulting frame.
 *
 * While the cluster is in `HU_MODE` the native tachometer owns the screen, so emission is
 * suspended and the current frame is regenerated as soon as `SAB_MODE` comes back.
 *
 * The engine reads [ScreenGrant], not the mode, and behaves on [ScreenGrant.ASSUMED] exactly as on
 * [ScreenGrant.CONFIRMED] with two differences: the mirror is told the handover is unconfirmed, and
 * the confirmation that may follow re-projects the mounted page with the projector's memory wiped,
 * because the frames written before it may never have been painted.
 *
 * Nothing here waits for the cluster to answer a frame except [writerJob]. A press, a call or the
 * loss of the screen is dealt with as it comes, whatever is still on the wire.
 */
class BaseStateManager(
    private val screenProjector: ScreenProjector,
    private val requestIdGenerator: RequestIdGenerator,
    private val rootPageFactory: () -> PageProvider,
    private val capabilities: VehicleCapabilitiesHolder,
    private val activeIndicators: ActiveIndicatorsPublisher,
    private val projectionMirror: ProjectionMirror,
    private val interruptSource: InterruptSource,
    /** The voice of whatever page is mounted, and the reason this class owns [speechJob]. */
    private val pageVoice: PageVoice?,
    /**
     * The cues of the session, and the single owner of the player. It arrives already wrapped in
     * the decorator that reads the setting, so nothing here knows the setting exists.
     */
    private val cuePlayer: CuePlayer,
    /** What holding ▼ opens when the rider gave that press a job of its own. */
    private val holdDownShortcut: HoldDownShortcut = HoldDownShortcut.None,
    /** The language the pages are written in. Whatever page is on screen is drawn again when it changes. */
    private val language: StateFlow<*> = MutableStateFlow(null),
    /** The turn to keep in sight under every other page. See [NavigationStrip]. */
    navInstruction: StateFlow<NavInstruction?> = MutableStateFlow(null),
    /** Whether the rider wants it there, and for how long. */
    navigationStripMode: StateFlow<NavigationStripMode> = MutableStateFlow(NavigationStripMode.ALWAYS),
    /** How long the handlebar has to have had a call in front before it can hang it up. See [hangsUp]. */
    private val hangUpGuard: Duration = HANG_UP_GUARD,
) {

    val stack = NavigationStack<PageProvider>()

    /** The page under the band: written before it, unread while something covers it, and drawn again after. */
    private val underBand = object : PopUpHost {
        override suspend fun pageWritten() {
            writerJob?.join()
        }

        override fun onCovered(popUp: ShownPopUp) {
            forgetAccepted()
            // The phone shows a call as a page of its own, so of a call popup it is told nothing.
            putOnMirror(popUp.takeIf { it.function == PopUpFunction.VOICE_INPUT })
        }

        override fun onUncovered() {
            putOnMirror(null)
            projectActivePage()
        }
    }

    /** What the cluster shows under the page, or over it when it has something urgent to say. */
    val popUpBand = DefaultPopUpBand(screenProjector, capabilities, activeIndicators, underBand)

    /** The [ShownPopUp.id] of the popup the mirror has, which is not every one that covers the page. */
    private var popUpOnMirror: String? = null

    private val navigationStrip = NavigationStrip(navInstruction, capabilities, popUpBand, navigationStripMode)

    /** The hold the engine is projecting in. It may trail [currentHold], which is the cluster's word. */
    @Volatile
    private var hold = ScreenHold()
    private var currentHold: StateFlow<ScreenHold>? = null
    private val grant: ScreenGrant get() = hold.grant

    /** Whether a frame may have been written on an assumed grant and not yet re-projected. */
    private var projectedOnAssumedGrant = false

    private var modeJob: Job? = null
    private var eventJob: Job? = null
    private var indicatorJob: Job? = null
    private var interruptJob: Job? = null
    private var languageJob: Job? = null
    private var redrawJob: Job? = null

    /**
     * The voice of the mounted page, and the single owner of it.
     *
     * Sibling of [redrawJob] and with exactly the same life: it is launched when the mounted page
     * changes identity and cancelled in the same three places — on the next page change, on
     * [stop], and with the session scope. That is what makes BACK and MENU cut an utterance
     * without a single line here that talks about cutting: both move the stack, the stack changes
     * the mounted page, this job dies and `invokeOnCancellation` stops the engine.
     */
    private var speechJob: Job? = null

    /** Says, once per session, why the cluster may be keeping its screen. See [start]. */
    private var handoverHintJob: Job? = null

    /** True from [start] until the rider hears the hint or the cluster hands the screen over. */
    private var handoverHintOwed = false

    /**
     * The page of the default stack whose help the rider has heard. Mounting it again with no other
     * one in between is coming back from an interruption, not entering, so it is not repeated.
     */
    private var guidedPage: PageProvider? = null

    /** True from such a return until the next press. */
    private var helpGiven = false

    /**
     * The work of the mounted page, and the single owner of it.
     *
     * Sibling of [speechJob] with the same three deaths, and one thing of its own: what it produces
     * is a [NavigationAction], and applying that action here would cancel this job from inside
     * itself. It goes out through [pageActions] instead, to be applied by [actionJob].
     */
    private var workJob: Job? = null

    /**
     * The cues of the mounted page, and the third sibling of [speechJob] and [workJob] with the
     * same three deaths: the next page change, [stop], and the session scope.
     */
    private var cueJob: Job? = null

    /**
     * Where a page's own work asks for navigation, and the reason it is a channel.
     *
     * `RENDEZVOUS` and not a buffer: a mounted page produces one action, at the end of its work,
     * and a queue of them would mean a page navigating twice from a mount that is already over.
     */
    private class Completion(val mount: Any, val action: NavigationAction)
    private var mount = Any()

    /** When the page was mounted, on the clock of [HandlebarEvent.ButtonPressed.pressedAt]. */
    private var mountedAt = System.nanoTime()
    private val pageActions = Channel<Completion>(Channel.RENDEZVOUS)

    /** Applies what [workJob] asks for, from outside the job that asked. Sibling of [eventJob]. */
    private var actionJob: Job? = null

    /** Scope of the connected session, needed to follow the mounted page's own ticks. */
    private var scope: CoroutineScope? = null

    /** The page the redraw collector is currently attached to. Identity, not equality. */
    private var renderedPage: PageProvider? = null

    /**
     * The page currently holding the interrupt stack, tracked here rather than read back off the
     * stack: a `Reset` from the page itself empties the interrupt stack without the source knowing,
     * and then `hasInterrupt` would disagree with what the source thinks it has claimed.
     */
    private var interruptingPage: PageProvider? = null

    /** A frame of [page] on its way out, written in [hold] and known to the mirror as [token]. */
    private class Render(
        val page: PageProvider,
        val call: CallInfo?,
        val frame: ProjectionFrame,
        val subjects: Map<FunctionId, Any>,
        val seenAs: Map<FunctionId, Any>,
        val token: Long,
        /** The ones it was drawn in, which may not be the current ones once its Receipt comes. */
        val mount: Any,
        val hold: ScreenHold
    )

    /** The frame [writerJob] writes next. A newer one takes its place: only the latest is worth writing. */
    private var nextRender: Render? = null

    /** The one coroutine that writes pages and waits for their Receipts, one frame at a time. */
    private var writerJob: Job? = null

    /**
     * Content the cluster took for [page] while it was in [hold], what its committing actions were
     * about, and the moment it did, comparable like [mountedAt].
     */
    private class AcceptedFrame(
        val page: PageProvider,
        val content: ProjectionFrame,
        val subjects: Map<FunctionId, Any>,
        val hold: ScreenHold,
        val since: Long
    )

    /**
     * What the rider can be reading, or null while the last frame waits for its Receipt or did not
     * get one. It is what a committing press is held against; see [MirrorAction.commits].
     */
    private var accepted: AcceptedFrame? = null

    /** That the cluster took, in [hold], a frame drawn with [value], and the first moment it did. */
    private class Seen(val value: Any, val hold: ScreenHold, val since: Long)

    /**
     * The last [MirrorAction.seenAs] of each key that the cluster took. Apart from [accepted], which
     * every frame in flight clears: figures that change by themselves would then drop good presses.
     */
    private val seen = mutableMapOf<FunctionId, Seen>()

    /** Token of the last frame written, so an older one answered late cannot pass for it. */
    private var lastRender = 0L

    /** Something covered the page: neither what was accepted nor what is still in flight counts. */
    private fun forgetAccepted() {
        accepted = null
        seen.clear()
        lastRender = 0L
    }

    /**
     * Draws [popUp] over the page on the phone, or takes down the one there was. It keeps no press for
     * itself: the only button it offers is the BACK of the page.
     */
    private fun putOnMirror(popUp: ShownPopUp?) {
        if (popUp == null && popUpOnMirror == null) return
        popUpOnMirror = null
        if (projectionMirror.state.value !is MirrorState.Projecting) return
        popUpOnMirror = popUp?.id
        projectionMirror.publishPopUp(
            popUp?.let { MirrorPopUp(it.id, it.content.text, it.function, listOfNotNull(backOfPage())) }
        )
    }

    private fun backOfPage(): MirrorAction? = stack.peek()?.let(::mirrorOf)?.actions?.firstOrNull {
        it.enabled && it.functionId == FunctionId.BACK && it.purpose == MirrorPurpose.Ordinary
    }

    /** For whoever closes a session: whether the band under the page may still be up on that motorcycle. */
    fun bottomBandMayBeUpOn(address: String): Boolean = popUpBand.mayBeUpOn(address)

    /** The cluster of that motorcycle has confirmed that the band is gone. */
    fun onBottomBandCleared(address: String) = popUpBand.onCleared(address)

    /** The calls drawn on the phone and handed to [writerJob], and the ones the cluster took. */
    private val callsDrawn = CallsShown()
    private val callsOnCluster = CallsShown()

    private var suspended = false
    private var onPriorityInterrupt: (() -> Unit)? = null

    fun isReadyForLab(requireConfirmedGrant: Boolean = true): Boolean =
        (!requireConfirmedGrant || grant == ScreenGrant.CONFIRMED) && interruptingPage == null &&
            !popUpBand.hasActiveOrPendingWork && stack.peek() !is WorkingPage

    /** Call inside session.confined so the engine owns suspension and mount changes together. */
    suspend fun setSuspended(suspended: Boolean, onPriorityInterrupt: (() -> Unit)? = null) {
        this.onPriorityInterrupt = if (suspended) onPriorityInterrupt else null
        this.suspended = suspended
        popUpBand.setSuspended(suspended)
        offerHandoverHint()
        if (suspended) {
            detachFromMountedPage()
            navigationStrip.setVisible(false)
            // Whoever suspends the engine may take the wire for itself right after this.
            popUpBand.settle()
        } else {
            screenProjector.invalidateShownBase()
            if (grant != ScreenGrant.NONE) {
                if (!stack.hasRoot) stack.installRoot(rootPageFactory())
                projectActivePage()
            }
        }
    }

    fun start(inputDispatcher: InputDispatcher, scope: CoroutineScope) {
        stop()
        this.scope = scope
        Log.i("Starting projection engine loop")
        popUpBand.start(scope)
        navigationStrip.start(scope)

        currentHold = inputDispatcher.screenHold
        hold = ScreenHold(losses = inputDispatcher.screenHold.value.losses)
        modeJob = scope.launch {
            inputDispatcher.screenHold.collect { onHoldChanged(it) }
        }

        // Undispatched, so a press received right after this method returns already has a listener.
        eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            inputDispatcher.eventsNotTaken().collect { received ->
                when (val event = received.event) {
                    is HandlebarEvent.ButtonPressed ->
                        if (isForMountedPage(event)) onButtonPressed(event, received.keptFromPage)

                    is HandlebarEvent.ItemSelected ->
                        if (isStillDrawn(event)) onItemSelected(event.index)

                    is HandlebarEvent.ModeChanged -> Unit
                }
            }
        }

        // The status bar has a single owner and no route of its own to the mirror. This is the one
        // place in the engine that already has a scope, a lifecycle and a symmetric stop().
        indicatorJob = scope.launch {
            activeIndicators.state.collect { projectionMirror.publishIndicators(it) }
        }

        // An incoming call reaches the rider as a page, not as a layer over one, so it arrives here
        // and not through a route of its own.
        interruptJob = scope.launch {
            interruptSource.interrupting.collect { onInterruptChanged(it) }
        }

        // Apart from the redraws of the page, which knows nothing of languages and must miss none of its own.
        languageJob = scope.launch {
            redrawOn(language).collect {
                pageVoice?.pageChanged()
                invalidate()
            }
        }

        handoverHintOwed = true
        offerHandoverHint()

        // The navigation a page's own work asks for, applied from the session and never from the
        // job that produced it: applying it cancels that job (see [workJob]).
        actionJob = scope.launch {
            for (completion in pageActions) {
                if (completion.mount === mount && renderedPage === stack.peek()) apply(completion.action)
            }
        }
    }

    /** [keptFromPage] is what the band said when it arrived, which may be over by the time it is dealt with. */
    private class Received(val event: HandlebarEvent, val keptFromPage: Boolean)

    /**
     * What is left for the pages. [Dispatchers.Unconfined] is the point of it: the interrupt source and
     * then the band are offered each press by whoever received it, not when this engine gets to it, and
     * the rest wait here without holding up the next one. A tap on the mirror is not offered: it is for
     * the page it was drawn on.
     */
    private fun InputDispatcher.eventsNotTaken(): Flow<Received> = events
        .mapNotNull(::offer)
        .buffer(Channel.UNLIMITED)
        .flowOn(Dispatchers.Unconfined)

    private fun offer(event: HandlebarEvent): Received? {
        if (event !is HandlebarEvent.ButtonPressed || event.source != InputSource.HANDLEBAR) return Received(event, false)
        // Whoever it is for: what matters there is that the cluster has seen a key.
        popUpBand.onPress(event)
        if (interruptSource.takePress(event)) return null
        // Read before the popup acts on the press, which may be what ends it.
        val kept = popUpBand.keepsFromPage(event)
        return if (popUpBand.takePress(event)) null else Received(event, kept)
    }

    fun stop() {
        suspended = false
        onPriorityInterrupt = null
        modeJob?.cancel()
        modeJob = null
        eventJob?.cancel()
        eventJob = null
        indicatorJob?.cancel()
        indicatorJob = null
        interruptJob?.cancel()
        interruptJob = null
        languageJob?.cancel()
        languageJob = null
        actionJob?.cancel()
        actionJob = null
        dropHandoverHint()
        detachFromMountedPage()
        writerJob?.cancel()
        writerJob = null
        pageVoice?.stop()
        guidedPage = null
        helpGiven = false
        scope = null
        interruptingPage = null
        navigationStrip.stop()
        popUpBand.stop()
        popUpOnMirror = null
        stack.clear()
        hold = ScreenHold()
        currentHold = null
        projectedOnAssumedGrant = false
        projectionMirror.clear()
    }

    /**
     * Mounts, redraws or withdraws the page claiming the screen.
     *
     * The claim is honoured whatever the mode: `projectActivePage` is what declines to write while
     * the tachometer owns the screen, so the page is already mounted when the cluster hands it over.
     */
    private fun onInterruptChanged(page: PageProvider?) {
        // It may have been claimed before the press that sent the call away, and only get here now.
        val claim = page.takeUnless { it is CallPageProvider && it.isBackgrounded }
        when {
            claim == null -> withdrawInterrupt()

            claim === interruptingPage -> {
                Log.d("Interrupting page %s redrawn", claim.name)
                projectActivePage()
            }

            else -> {
                Log.i("Page %s is claiming the screen", claim.name)
                // A claim replaces the one before it; it does not pile on top of it.
                // `PriorityInterruptSource` never emits a `null` between two claimants — a message
                // holding the screen and then a call arriving is one emission after another — so
                // without this the first page stayed underneath the second, and every subpage it
                // had pushed with it. `Play` on the prompt page puts the reading on this very
                // stack, which is what makes those fossils reachable: one BACK off the call landed
                // on a message belonging to a claim that was already over.
                stack.clearInterrupt()
                interruptingPage = claim
                offerHandoverHint()
                stack.interrupt(claim)
                projectActivePage()
            }
        }
        if (suspended && claim != null) onPriorityInterrupt?.invoke()
    }

    private fun withdrawInterrupt() {
        val withdrawn = interruptingPage ?: return
        Log.i("Page %s no longer claims the screen", withdrawn.name)
        interruptingPage = null
        offerHandoverHint()
        stack.clearInterrupt()

        // A claim raised before the cluster ever handed the screen over leaves nothing on the
        // default stack, and withdrawing it would strand the cluster on the frame of a page that is
        // gone. The root goes up instead, for the same reason `pop` never empties the default stack.
        if (!stack.hasRoot && grant != ScreenGrant.NONE) {
            stack.installRoot(rootPageFactory())
        }
        projectActivePage()
    }

    /**
     * Waits for the moment to say the hint, starting over each time: an interruption cuts
     * it on the spot and puts it off instead of using it up.
     *
     * The mirror already carries the verdict of the wait that ran out, so this adds no timer and no
     * request.
     */
    private fun offerHandoverHint() {
        handoverHintJob?.cancel()
        handoverHintJob = null
        val voice = pageVoice ?: return
        if (!handoverHintOwed || interruptingPage != null || suspended) return
        handoverHintJob = scope?.launch {
            voice.inCall.distinctUntilChanged().collectLatest { inCall ->
                if (inCall) return@collectLatest
                projectionMirror.state.first { it is MirrorState.ClusterOwnsScreen && it.grantOverdue }
                voice.say(
                    listOf(SpeechRequest.helpOnly(SpeechHelp.CLUSTER_KEEPS_SCREEN)),
                    onHelpHeard = ::dropHandoverHint
                )
            }
        }
    }

    private fun dropHandoverHint() {
        handoverHintOwed = false
        handoverHintJob?.cancel()
        handoverHintJob = null
    }

    /**
     * Lets go of the page the redraw, the voice, the cues and the work were following.
     *
     * All four jobs and [renderedPage] move together on purpose. Cancelling the jobs while still
     * remembering the page as attached would leave it **mute for good**: the next
     * `projectActivePage` would find `page === renderedPage`, launch nothing, and the one key of a
     * page that exists to speak would do nothing for the rest of the session.
     */
    private fun detachFromMountedPage() {
        redrawJob?.cancel()
        redrawJob = null
        speechJob?.cancel()
        speechJob = null
        cueJob?.cancel()
        cueJob = null
        workJob?.cancel()
        workJob = null
        mount = Any()
        renderedPage = null
        nextRender = null
        forgetAccepted()
        callsDrawn.clear()
        callsOnCluster.clear()
    }

    /** Re-projects the active page without touching the stack. */
    fun invalidate() = projectActivePage()

    private fun onHoldChanged(next: ScreenHold) {
        val lost = next.losses != hold.losses
        val granted = next.grant
        hold = next
        if (lost || granted != ScreenGrant.NONE) dropHandoverHint()
        if (suspended) return
        if (lost || granted == ScreenGrant.NONE) {
            Log.i("Cluster returned to HU_MODE: suspending frame emission")
            // The stack is not cleared, so coming back re-projects the same page and the mirror
            // recovers it intact. What does not survive is the voice: a warning on the dashboard
            // takes the screen back mid-sentence, and a page the rider can
            // no longer see must not keep talking to him.
            detachFromMountedPage()
            if (lost) screenProjector.invalidateShownBase()
            projectionMirror.publishClusterOwnsScreen()
            popUpOnMirror = null
            // Written without the screen: the cluster never takes the band down by itself, and an old turn
            // must not stay on a dash nobody is updating. A call is left alone, because there it is the one
            // way to answer it. The turn goes first, or it would be seen for a moment behind the voice.
            navigationStrip.setVisible(false)
            popUpBand.withdraw(PopUpFunction.VOICE_INPUT)
            popUpBand.forgetShown()
        }
        // Lost and back already, when the engine only gets to see the end of it.
        if (granted == ScreenGrant.NONE) return

        // Not `stack.isEmpty`, which counts the interrupt stack too. A call already ringing when
        // the cluster hands the screen over claims that stack from HU_MODE, and reading it as
        // "there is already a page" left the default stack with no root at all: the first MENU
        // press then reset the interruption away, found nothing underneath and froze the cluster on
        // the frame it happened to be showing.
        if (granted == ScreenGrant.ASSUMED) {
            Log.w("Projecting without a 0x09: the cluster has not confirmed the handover")
            projectedOnAssumedGrant = true
        } else if (projectedOnAssumedGrant) {
            // Same coroutine as the write below, so the wipe cannot land after it.
            Log.i("Handover confirmed after projecting without it: writing the current page again")
            projectedOnAssumedGrant = false
            screenProjector.invalidateShownBase()
            popUpBand.forgetShown()
        }

        if (!stack.hasRoot) {
            Log.i("Entering SAB_MODE: mounting the root page")
            stack.installRoot(rootPageFactory())
        }
        projectActivePage()
    }

    /**
     * Whether a press was aimed at what is mounted now. A touch names the drawing it was made on, which
     * is exact. Its moment is not asked as well: only a press that commits depends on it.
     */
    private fun isForMountedPage(press: HandlebarEvent.ButtonPressed): Boolean = when (press.source) {
        InputSource.HANDLEBAR -> renderedPage === stack.peek() && press.pressedAt > mountedAt
        InputSource.MIRROR -> isStillDrawn(press)
    }

    /**
     * The drawing a touch was made on, or null if the page, the screen or the notice over it are not the
     * ones there were. The loss of the screen is asked of the cluster and not of the engine, which may
     * still have to hear of it.
     */
    private fun drawingTouched(renderToken: Long?): MirrorState.Projecting? {
        if (renderedPage !== stack.peek() || currentHold?.value?.losses != hold.losses) return null
        return projectionMirror.drawing(renderToken)?.takeIf { it.popUp?.id == popUpOnMirror }
    }

    /**
     * Whether what [touch] acts on is still what was drawn under the finger. The drawing says what that
     * was, and not whether it holds: the same thing may have been drawn again since, and a page that
     * changed may still have to be. The object is told by [MirrorAction.subject].
     *
     * An answer to a call is about the one it was drawn for, wherever that one is by now, so it goes
     * through whatever is drawn since: another one coming in must not be what stops the rider from
     * hanging up. See [callShownFor].
     */
    private fun isStillDrawn(touch: HandlebarEvent.ButtonPressed): Boolean {
        val drawing = drawingTouched(touch.renderToken) ?: return false
        if (drawing.popUp != null) return drawing.popUp.actions.any { it.answersTo(touch.functionId) }
        val drawn = drawing.page.actionOn(touch.functionId) ?: return false
        // Read off the page and not off the screen that sent the touch: it holds if that screen is wrong.
        if (drawn.purpose != MirrorPurpose.Ordinary) {
            Log.w("Touch %s refused on page %s", touch.functionId, drawing.page.pageName)
            return false
        }
        if (renderedPage is CallPageProvider && drawn.subject != null) return true
        return drawn == stack.peek()?.let(::mirrorOf)?.actionOn(touch.functionId) || redrawInstead(drawing)
    }

    private fun isStillDrawn(touch: HandlebarEvent.ItemSelected): Boolean {
        val drawing = drawingTouched(touch.renderToken) ?: return false
        val drawn = drawing.page.entryAt(touch.index) ?: return false
        return drawn.subject == stack.peek()?.let(::mirrorOf)?.entryAt(touch.index)?.subject || redrawInstead(drawing)
    }

    /** The page changed under the touch. It is drawn again, so that the next one is made on what is there. */
    private fun redrawInstead(drawing: MirrorState.Projecting): Boolean {
        Log.i("Touch on page %s dropped: what it was made on is no longer there", drawing.page.pageName)
        projectActivePage()
        return false
    }

    private fun onItemSelected(index: Int) {
        if (suspended) return
        pageVoice?.skipHelp()
        helpGiven = false
        if (grant == ScreenGrant.NONE) return
        val page = stack.peek() ?: return
        apply(page.onItemSelected(index))
    }

    private fun onButtonPressed(press: HandlebarEvent.ButtonPressed, keptFromPage: Boolean) {
        val functionId = press.functionId
        if (suspended) return
        pageVoice?.skipHelp()
        helpGiven = false
        if (grant == ScreenGrant.NONE) {
            return
        }

        val page = stack.peek() ?: return
        // Asked again, because another call may have begun to ring since. An alert keeps every key.
        val isAlert = stack.hasInterrupt && page !is CallPageProvider
        if ((keptFromPage || popUpBand.keepsFromPage(press)) && !isAlert) {
            Log.i("Press %s kept from page %s: it is for the popup or for nobody", functionId, page.name)
            return
        }
        if (functionId == FunctionId.VOLUME_MUTE && holdDownLabelOn(page) != null) {
            openHoldDownShortcut(page)
            return
        }
        if (!canActOn(page, press)) {
            Log.i("Press %s on page %s dropped: the cluster is not showing what it would act on", functionId, page.name)
            // A lost frame would leave the key dead until the page changed.
            if (writesPages && !isWaitingForReceipt) projectActivePage()
            return
        }
        if (page is CallPageProvider) {
            val shown = callShownFor(press)
            // With no menu on the cluster to go back to, the next SELECT would open an entry nobody has seen.
            val isWayOut = functionId == FunctionId.BACK || functionId == FunctionId.MENU
            if (isWayOut && !writesPages && press.source == InputSource.HANDLEBAR && shown?.status == CallStatus.ACTIVE) {
                Log.i("Press %s dropped: this cluster shows no menu to leave the call for", functionId)
                return
            }
            // Settled before drawing again, which the cluster may take there and then.
            val isHeldBack = functionId == FunctionId.SELECT && shown?.status == CallStatus.ACTIVE && !hangsUp(press, shown)
            // A lost frame would leave the call it was about out of reach of the handlebar.
            if (writesPages && page.isLive && !isCallOnCluster && !isWaitingForReceipt) projectActivePage()
            if (isHeldBack) {
                Log.i("Press %s dropped: the call has not been on the cluster for long enough to hang it up", functionId)
                return
            }
            apply(page.onInput(functionId, shown))
        } else {
            apply(page.onInput(functionId))
        }
    }

    /**
     * The call [press] is about, which may be over by now. A tap is about the one drawn under the finger.
     * The handlebar is about the last one the cluster had accepted, even with another coming in.
     *
     * With no call on the cluster there is nothing to mix up, so the one coming in answers to the first
     * press, whether or not the cluster has accepted its frame. If what the cluster showed is forgotten,
     * there may have been one, and the press is for nobody.
     */
    private fun callShownFor(press: HandlebarEvent.ButtonPressed): CallInfo? {
        press.renderToken?.let { return callsDrawn.drawnAs(it) }
        if (callsOnCluster.isForgotten(press.pressedAt)) return null
        return callsOnCluster.at(press.pressedAt) ?: callsDrawn.at(press.pressedAt)
    }

    /**
     * Whether the cluster has taken the call as it is drawn now. One that is up also has to be taken in this
     * mount and hold, or it could never be hung up from the handlebar.
     */
    private val isCallOnCluster: Boolean
        get() {
            val drawn = callsDrawn.current
            return callsOnCluster.current == drawn &&
                (drawn?.status != CallStatus.ACTIVE || callsOnCluster.isCurrentIn(mount, hold))
        }

    /**
     * Whether [press] may hang up [shown]. The key that answers a call is the one that ends it, and the one
     * that opens it from the menu too, so from the handlebar it has to have been in front of the rider for
     * [hangUpGuard]. On the phone the button is already one to hold.
     */
    private fun hangsUp(press: HandlebarEvent.ButtonPressed, shown: CallInfo): Boolean {
        if (press.source == InputSource.MIRROR) return true
        if (hold != currentHold?.value) return false
        // Never the last one drawn where pages are written: the cluster may have refused it.
        val screen = if (writesPages) callsOnCluster else callsDrawn
        // Nor what it took in an earlier mount or hold: the wait starts again with each.
        val since = screen.upSince(shown, press.pressedAt, mount, hold) ?: return false
        return press.pressedAt - since >= hangUpGuard.inWholeNanoseconds
    }

    /**
     * What holding ▼ does on [page] when it is not the page's own mute, or null when it is.
     *
     * A page that claimed the screen keeps every key: any press cancels a crash countdown, and mute
     * silences a call. A live call keeps it too when the rider opened it from the carousel.
     */
    private fun holdDownLabelOn(page: PageProvider): MirrorActionToken? =
        holdDownShortcut.label.takeUnless {
            stack.hasInterrupt || (page is CallPageProvider && page.isLive)
        }

    /** Lands right above the root, so BACK and MENU lead out of it as from the carousel. */
    private fun openHoldDownShortcut(from: PageProvider) {
        val target = holdDownShortcut.pageFrom(from)
        // The cluster may repeat the key while it is held.
        if (target === from) return
        stack.resetToRoot()
        apply(NavigationAction.Next(target))
    }

    /**
     * What is drawn of [page]. The mirror's mute zone emits the same key, so it has to name what that key
     * does now. Whatever compares a drawing with the page goes through here too, or the two never match.
     */
    private fun mirrorOf(page: PageProvider): MirrorPage {
        val mirrored = page.mirror()
        val label = holdDownLabelOn(page) ?: return mirrored
        return mirrored.copy(
            actions = mirrored.actions.map {
                if (it.functionId == FunctionId.VOLUME_MUTE) it.copy(token = label) else it
            }
        )
    }

    private fun PageProvider.commitsOn(functionId: FunctionId): Boolean =
        mirror().actions.any { it.commits && it.answersTo(functionId) }

    /**
     * Whether the rider knew what [press] would do. With a cluster that takes no pages nobody has read
     * anything on it, so from the handlebar it goes through only if it commits to nothing. A live call is
     * the exception: it rings, PHONE is lit, and its two keys do what they do on any motorcycle.
     */
    private fun canActOn(page: PageProvider, press: HandlebarEvent.ButtonPressed): Boolean {
        val commits = page.commitsOn(press.functionId)
        if (writesPages) return (!commits || wasReading(page, press)) && hasSeen(page, press)
        if (press.source == InputSource.MIRROR || (page is CallPageProvider && page.isLive)) return true
        return !commits && press.functionId !in mirrorOf(page).seenAs()
    }

    /**
     * Whether [press] was made with the cluster already showing what [page] holds now. The hold is asked
     * of the cluster and not of the engine, which may still have to hear that the screen went and came
     * back.
     */
    private fun wasReading(page: PageProvider, press: HandlebarEvent.ButtonPressed): Boolean =
        accepted?.let {
            it.page === page && it.hold == currentHold?.value && press.pressedAt > it.since &&
                page.render(MIRROR_REQUEST_ID) == it.content && mirrorOf(page).subjects() == it.subjects
        } ?: false

    /**
     * Whether the cluster had shown what the key of [press] is about before it was made; see
     * [MirrorAction.seenAs]. A touch names the drawing it was made on, which says more.
     */
    private fun hasSeen(page: PageProvider, press: HandlebarEvent.ButtonPressed): Boolean {
        if (press.source == InputSource.MIRROR) return true
        val wanted = mirrorOf(page).seenAs()[press.functionId] ?: return true
        val shown = seen[press.functionId] ?: return false
        return shown.value == wanted && shown.hold == currentHold?.value && press.pressedAt > shown.since
    }

    private val isWaitingForReceipt: Boolean
        get() = (projectionMirror.state.value as? MirrorState.Projecting)?.delivery == MirrorDelivery.InFlight

    /**
     * The one place a [NavigationAction] moves the stack, whether it came from a press or from the
     * work of the mounted page.
     */
    private fun apply(action: NavigationAction) {
        if (suspended) return
        when (action) {
            is NavigationAction.Next -> {
                stack.push(action.page)
                cuePlayer.play(Cue.ENTER)
                projectActivePage()
            }

            NavigationAction.Pop -> {
                if (stack.pop() != null) {
                    // Inside the `if` and not before it: a `Pop` on the root moves nothing, and a
                    // LEAVE there would announce a departure that did not happen.
                    cuePlayer.play(Cue.LEAVE)
                    settleCallClaim()
                    projectActivePage()
                }
            }

            is NavigationAction.Replace -> {
                stack.replace(action.page)
                projectActivePage()
            }

            is NavigationAction.Interrupt -> {
                stack.interrupt(action.page)
                projectActivePage()
            }

            NavigationAction.Reset -> {
                stack.resetToRoot()
                settleCallClaim()
                projectActivePage()
            }

            NavigationAction.Invalidate -> projectActivePage()

            NavigationAction.None -> Unit
        }
    }

    /**
     * A call that still claims the screen gets it back. One that is over or sent away lets go of it here:
     * the source may go straight on to the next call, which comes as the very same page, and that one
     * would only be redrawn if it still passed for mounted.
     */
    private fun settleCallClaim() {
        val claim = interruptingPage as? CallPageProvider ?: return
        if (claim.isLive && !claim.isBackgrounded) {
            if (!stack.hasInterrupt) stack.interrupt(claim)
        } else {
            stack.clearInterrupt()
            interruptingPage = null
            offerHandoverHint()
        }
    }

    /** Whether a page is written at all. Without it the rider has the phone, the voice and the indicators. */
    private val writesPages: Boolean get() = capabilities.state.value.supportsPages

    /**
     * Mounts whatever is on top of the stack, draws it on the mirror and hands its frame to
     * [writerJob]. It never waits for the cluster, and neither does whoever calls it.
     *
     * With a cluster that takes no pages everything happens but the frame: the page is mounted, speaks
     * and works, and nothing is left waiting for a Receipt that cannot come.
     */
    private fun projectActivePage() {
        if (suspended) return
        if (grant == ScreenGrant.NONE) {
            return
        }
        var page = stack.peek() ?: return
        while (page !== interruptingPage && page is CallPageProvider && page.shouldPopWhenStale && stack.size > 1) {
            stack.pop()
            page = stack.peek() ?: return
        }
        if (page === interruptingPage && page is CallPageProvider && !page.isLive) return

        val s = scope ?: return
        if (page !== renderedPage) {
            forgetAccepted()
            // It was about the page that goes, and its button with it: the phone must not hide the new one.
            putOnMirror(null)
            redrawJob?.cancel()
            mount = Any()
            mountedAt = System.nanoTime()
            renderedPage = page
            redrawJob = s.launch {
                page.invalidations.collect {
                    pageVoice?.pageChanged()
                    invalidate()
                }
            }

            // The voice lives and dies with the mount, next to the redraw. `collectLatest` and not
            // `collect`: a second script is a repeat, so it cancels the one still being said
            // instead of queueing behind it.
            speechJob?.cancel()
            val interrupting = stack.hasInterrupt
            helpGiven = !interrupting && page === guidedPage
            if (!interrupting && !helpGiven) guidedPage = null
            speechJob = if (page is SpeakingPage && pageVoice != null) {
                s.launch {
                    page.speech.collectLatest { script ->
                        pageVoice.say(script, withHelp = !helpGiven, helpNow = page::helpNow) {
                            if (!interrupting) guidedPage = page
                            page.onHelpHeard(script)
                        }
                    }
                }
            } else {
                null
            }

            // The cues, next to the voice and with the same three deaths. Two differences, both
            // deliberate:
            //  - `collect` and not `collectLatest`: two cues are two events and both have to sound.
            //    Today `play` does not suspend so the two would behave alike, which is exactly why
            //    the honest one is used.
            //  - UNDISPATCHED: the flow drops what nobody is collecting, and the first cue of a
            //    mount — the LISTEN the dialler emits from `work()` — arrives microseconds later.
            //    This registers the subscription before this method returns, so `workJob` cannot
            //    outrun it.
            cueJob?.cancel()
            cueJob = if (page is CuingPage) {
                s.launch(start = CoroutineStart.UNDISPATCHED) {
                    page.cues.collect { cuePlayer.play(it) }
                }
            } else {
                null
            }

            // And the work, on the same mount and with the same three deaths. What it asks for
            // leaves by the channel: applying it here would cancel this very job.
            workJob?.cancel()
            workJob = if (page is WorkingPage) {
                val origin = mount
                s.launch { pageActions.send(Completion(origin, page.work())) }
            } else {
                null
            }
        }

        // After the mount and not before it, so that a page that starts again is still listened to.
        if (page.isOver) return

        val frame = if (writesPages) page.render(requestIdGenerator.nextId()) else null
        if (frame != null) Log.i("Emitting projection frame for page %s (requestId=%d)", page.name, frame.requestId)

        // Mirror first, verdict after. That order is what makes a rejection leave the mirror
        // painted and marked stale, which is the truth: the cluster still shows the previous page.
        val twin = mirrorOf(page)
        val token = projectionMirror.publishPage(twin, stack.snapshot().map { it.name }, mount)
        val call = (page as? CallPageProvider)?.drawnCall
        callsDrawn.show(call, since = System.nanoTime(), renderToken = token, mount, hold)
        if (frame == null) {
            projectionMirror.publishDelivery(token, MirrorDelivery.IndicatorsOnly)
        } else {
            // The page being written, if any, is not worth asking for its Receipt again.
            if (writerJob?.isActive == true) screenProjector.supersedeBaseScreen()
            nextRender = Render(page, call, frame, twin.subjects(), twin.seenAs(), token, mount, hold)
            if (writerJob?.isActive != true) {
                writerJob = s.launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) write(nextRender?.also { nextRender = null } ?: break)
                }
            }
        }
        navigationStrip.setVisible(!page.hidesNavigationStrip)
    }

    /**
     * Writes [render] and waits for its verdict. A Receipt confirms this very frame, in the hold it was
     * written in, and nothing else.
     */
    private suspend fun write(render: Render) {
        val before = accepted
        accepted = null
        lastRender = render.token
        val underPopUp = popUpBand.covering != null
        val result = screenProjector.updateBaseScreen(render.frame)
        val failure = result.exceptionOrNull()
        if (failure is ProjectionSupersededException || failure is ControlPointExclusiveHoldException) {
            // Not a verdict of the cluster, so the mirror is told nothing: the page that took its place, or
            // this one once the lab lets go, publishes its own. Without the exception, which the journal
            // would count as something to look into.
            Log.d("Page %s gave way before the cluster answered", render.page.name)
            return
        }
        if (failure != null) Log.w(failure, "Could not project page %s", render.page.name)
        if (result.isSuccess && render.hold == currentHold?.value) {
            callsOnCluster.show(render.call, since = System.nanoTime(), renderToken = render.token, render.mount, render.hold)
        }
        if (result.isSuccess && render.token == lastRender && !underPopUp) {
            val content = render.frame.withoutRequestId()
            // The same content about the same objects, painted again, has been readable all along.
            accepted = before?.takeIf {
                it.page === render.page && it.hold == render.hold && it.content == content &&
                    it.subjects == render.subjects
            } ?: AcceptedFrame(render.page, content, render.subjects, render.hold, since = System.nanoTime())
            for ((key, value) in render.seenAs) {
                val known = seen[key]?.takeIf { it.value == value && it.hold == render.hold }
                seen[key] = known ?: Seen(value, render.hold, since = System.nanoTime())
            }
        }
        val confirmed = render.hold.grant == ScreenGrant.CONFIRMED
        projectionMirror.publishDelivery(render.token, mirrorDeliveryOf(result, handoverConfirmed = confirmed))
    }
}

/** What each committing key of this page is about, for those that say so, whatever order they come in. */
private fun MirrorPage.subjects(): Map<FunctionId, Any> = buildMap {
    for (action in actions) {
        val subject = action.subject.takeIf { action.commits } ?: continue
        for (key in action.aliases + action.functionId) put(key, subject)
    }
}

/** What each key of this page has to have been seen as, for those that say so. */
private fun MirrorPage.seenAs(): Map<FunctionId, Any> = buildMap {
    for (action in actions) {
        val value = action.seenAs ?: continue
        for (key in action.aliases + action.functionId) put(key, value)
    }
}

private fun MirrorAction.answersTo(key: FunctionId): Boolean = functionId == key || key in aliases

private fun MirrorPage.actionOn(key: FunctionId): MirrorAction? =
    actions.firstOrNull { it.enabled && it.answersTo(key) }

private fun MirrorPage.entryAt(index: Int): MirrorItem? = (content as? MirrorContent.Items)?.entries?.getOrNull(index)

private fun ProjectionFrame.withoutRequestId(): ProjectionFrame = when (this) {
    is ProjectionFrame.LiveScreen -> copy(requestId = MIRROR_REQUEST_ID)
    is ProjectionFrame.MenuScreen -> copy(requestId = MIRROR_REQUEST_ID)
    else -> this
}
