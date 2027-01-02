package com.opensab.cluster.ride

import com.opensab.cluster.CuingPage
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.audio.Cue
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What the actions page did, told to the ride page because the other one is gone by then. */
enum class RideNotice(internal val token: SpeechToken, internal val cue: Cue) {
    SPOT_MARKED(SpeechToken.RIDE_SPOT_MARKED, Cue.SUCCESS),
    RIDE_ENDED(SpeechToken.RIDE_ENDED, Cue.SUCCESS),
    NOTHING_TO_SAVE(SpeechToken.RIDE_NOTHING_TO_SAVE, Cue.FAILURE)
}

/**
 * The ride being recorded: its figures, and pausing, resuming or starting it from the handlebar.
 *
 * `BACK` does not leave this page, it is the key of the ride. What it does changes with the ride, and
 * the ride can stop by itself, so its action says what the cluster must have shown for a press to
 * count: see [backAction].
 *
 * Every phrase goes in a script of its own and none names a menu entry: with menus kept quiet, a
 * script that names one is not said at all.
 */
class RidePageProvider(
    private val controller: RideController,
    private val settings: StateFlow<RideSettings>,
    private val copy: ClusterTextResolver,
    private val figures: RideFigures,
    private val volumeSource: VolumeSource?,
    private val actionsPageFactory: (segmentId: String, onDone: (RideNotice) -> Unit) -> PageProvider,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : WorkingPage, SpeakingPage, CuingPage {

    override val name: String = "RidePage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val hidesIdleStrips: Set<PopUpFunction> = setOf(PopUpFunction.RIDE_SUMMARY)

    /** What the last frame for the cluster was drawn with. The mirror only reads, so it does not count. */
    private var projected: RideFace? = null

    private val _cues = cueEmitter()
    override val cues: Flow<Cue> = _cues.asSharedFlow()

    /** Conflated: there is one voice, and the newest thing to say is the one worth hearing. */
    private val scripts = Channel<List<SpeechRequest>>(Channel.CONFLATED)

    /** The summary is said on entering, once per instance: coming back from a call is not entering. */
    private var openingOffered = false

    /** False while the help is owed: something may have cut the opening script before it. */
    private var helpHeard = false

    /** The ride [RideController.startNew] accepted and that has not been seen to open, or not to. */
    private val pendingStart = MutableStateFlow<String?>(null)

    /** What the actions page did, until its cue sounds. */
    private var pendingNotice: RideNotice? = null

    override val speech: Flow<List<SpeechRequest>> = scripts.receiveAsFlow().onStart {
        if (!openingOffered) {
            openingOffered = true
            scripts.trySend(listOf(summary().copy(help = controller.help())))
        } else if (!helpHeard && pendingNotice == null) {
            // With a notice waiting the help would only be cut by it.
            controller.help()?.let { emit(listOf(SpeechRequest.helpOnly(it))) }
        }
    }

    override fun helpNow(request: SpeechRequest): SpeechRequest =
        if (request.help == null) request else request.copy(help = controller.help())

    override fun onHelpHeard(script: List<SpeechRequest>) {
        helpHeard = true
    }

    private fun summary(): SpeechRequest = controller.summary(settings.value.distanceUnit, nowMillis())

    private fun say(request: SpeechRequest) {
        scripts.trySend(listOf(request))
    }

    private fun onNotice(notice: RideNotice) {
        pendingNotice = notice
        say(SpeechRequest(notice.token))
    }

    private fun face(): RideFace =
        RideFace.of(controller, settings.value.distanceUnit, nowMillis(), copy, figures)

    override fun render(requestId: Int): ProjectionFrame {
        val face = face()
        if (requestId != MIRROR_REQUEST_ID) projected = face
        return LiveScreenPresets.ride(
            requestId = requestId,
            header = copy.resolve(ClusterToken.HEADER_RIDE),
            line1 = face.line1,
            line2 = face.line2,
            leftIcon = face.leftIcon,
            canOpenActions = face.canOpenActions
        )
    }

    /**
     * Only when what is drawn differs from the last frame: the ride changes with every fix and the
     * figures do not. The first value is compared too, because the ride can change between that frame
     * and the first collection. The pulse is for the clock, which moves without a fix.
     */
    override val invalidations: Flow<Unit> =
        combine(controller.live, controller.halted, settings, pulse()) { _, _, _, _ -> }.transform {
            val face = face()
            when (projected) {
                null -> projected = face
                face -> Unit
                else -> emit(Unit)
            }
        }

    private fun pulse(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(CLOCK_PULSE)
        }
    }

    override fun mirror(): MirrorPage = mirrorPageOf(
        name,
        render(MIRROR_REQUEST_ID),
        actions = listOf(
            backAction(face().key),
            MirrorAction(
                token = MirrorActionToken.OPEN,
                functionId = FunctionId.SELECT,
                slot = MirrorSlot.RIGHT,
                enabled = controller.live.value != null,
                subject = controller.live.value?.segmentId
            ),
            MirrorAction(
                token = MirrorActionToken.RIDE_SUMMARY,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.EXTRA,
                aliases = setOf(FunctionId.NEXT)
            ),
            MirrorAction(MirrorActionToken.VOLUME_UP, FunctionId.VOLUME_UP, MirrorSlot.UP),
            MirrorAction(MirrorActionToken.VOLUME_DOWN, FunctionId.VOLUME_DOWN, MirrorSlot.DOWN),
            MirrorAction(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.LEFT),
            MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        )
    )

    /**
     * Starting a ride needs the stopped one on the cluster, as it is now: a press meant to pause can
     * arrive just after the battery closed the ride. Pausing and resuming only need the cluster to have
     * shown that ride once, so that a second press on "start" does not pause the new one unseen, and
     * figures that keep changing drop nothing.
     */
    private fun backAction(key: RideKeySubject?) = MirrorAction(
        token = if (key == null || key.intent == RideIntent.PAUSE) MirrorActionToken.PAUSE else MirrorActionToken.PLAY,
        functionId = FunctionId.BACK,
        slot = MirrorSlot.PRIMARY,
        enabled = key != null,
        commitsHere = key?.intent == RideIntent.START,
        subject = key,
        seenAs = key?.takeIf { it.intent != RideIntent.START }?.segmentId
    )

    override fun onInput(functionId: FunctionId): NavigationAction = when (functionId) {
        FunctionId.BACK -> onBack()

        FunctionId.SELECT -> controller.live.value?.segmentId
            ?.let { NavigationAction.Next(actionsPageFactory(it, ::onNotice)) }
            ?: NavigationAction.None

        FunctionId.PREVIOUS, FunctionId.NEXT -> {
            say(summary())
            NavigationAction.Invalidate
        }

        FunctionId.VOLUME_UP -> {
            volumeSource?.raise()
            NavigationAction.None
        }

        FunctionId.VOLUME_DOWN -> {
            volumeSource?.lower()
            NavigationAction.None
        }

        FunctionId.VOLUME_MUTE -> {
            volumeSource?.toggleMute()
            NavigationAction.None
        }

        FunctionId.MENU -> NavigationAction.Reset

        else -> NavigationAction.None
    }

    private fun onBack(): NavigationAction {
        when (face().key?.intent) {
            RideIntent.PAUSE -> if (controller.pause()) say(summary()) else _cues.tryEmit(Cue.FAILURE)
            RideIntent.RESUME -> {
                val resumed = controller.resume()
                if (!resumed) _cues.tryEmit(Cue.FAILURE)
                // Refused for the battery, the ride has closed: the summary says so.
                if (resumed || controller.live.value == null) say(summary())
            }
            // Accepted is not started: nothing is said until the ride opens. See [awaitStart].
            RideIntent.START -> controller.startNew()?.let { pendingStart.value = it } ?: _cues.tryEmit(Cue.FAILURE)
            null -> return NavigationAction.None
        }
        return NavigationAction.Invalidate
    }

    /** With the log turned off, the entry this page was opened from is gone. */
    override suspend fun work(): NavigationAction = coroutineScope {
        launch { cueNotice() }
        launch { awaitStart() }
        settings.first { !it.enabled }
        coroutineContext.cancelChildren()
        NavigationAction.Reset
    }

    /** Leaving the actions page has a cue of its own, and two at once would be neither. */
    private suspend fun cueNotice() {
        val notice = pendingNotice ?: return
        delay(NOTICE_DELAY)
        pendingNotice = null
        _cues.tryEmit(notice.cue)
    }

    /**
     * Tells how each accepted start ended, once. It can be long after: with a call over the page nobody
     * is here, and by the time it is back the ride may have opened and closed again, which is no failure.
     */
    private suspend fun awaitStart() {
        combine(pendingStart, controller.live, controller.halted) { _, _, _ -> }.collect {
            val segmentId = pendingStart.value ?: return@collect
            val live = controller.live.value
            val halt = controller.halted.value
            if (live == null && halt == null) return@collect
            pendingStart.value = null
            when (segmentId) {
                live?.segmentId -> {
                    _cues.tryEmit(Cue.SUCCESS)
                    say(SpeechRequest(SpeechToken.RIDE_STARTED))
                }
                halt?.last?.segmentId.takeIf { live == null } -> say(summary())
                else -> {
                    _cues.tryEmit(Cue.FAILURE)
                    say(summary())
                }
            }
        }
    }

    private companion object {
        val CLOCK_PULSE = 5.seconds

        /** The cue of leaving a page lasts 100 ms. */
        val NOTICE_DELAY = 120.milliseconds
    }
}
