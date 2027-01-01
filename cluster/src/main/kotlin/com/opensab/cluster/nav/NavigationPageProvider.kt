package com.opensab.cluster.nav

import com.opensab.cluster.CuingPage
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.audio.Cue
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavigationManager
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.speech.SpeechWord
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Live navigation page pushed when the rider selects the navigation entry of the root menu.
 *
 * While guiding it has two views, and up and down go from one to the other: the turn, and what ends the
 * guidance. The volume keys do nothing else there. Without guidance there is only standby.
 */
class NavigationPageProvider(
    private val navInstruction: StateFlow<NavInstruction?>,
    /** No default: one would be a page painting English because the graph forgot. */
    private val copy: ClusterTextResolver,
    private val navigationManager: NavigationManager?,
    private val volumeSource: VolumeSource?,
    /** Null where there is nothing to stop, as in a preview. */
    private val navigationStop: NavigationStop?,
    /** No default, as with [copy]: without it the own route would paint blank. */
    private val routeWriter: RouteInstructionWriter
) : SpeakingPage, CuingPage {

    private val _cues = cueEmitter()
    override val cues: Flow<Cue> = _cues.asSharedFlow()

    override val name: String = "NavigationPage"

    /** Conflated: a second SELECT while the first repeat is still queued replaces it. */
    private val scripts = Channel<List<SpeechRequest>>(Channel.CONFLATED)

    /** What the rider asked to see. Whether it is there to be seen is [isOnStop]. */
    @Volatile
    private var isStopChosen = false

    private val canStop: Boolean
        get() = navInstruction.value != null && navigationStop?.available?.value == true

    private val isOnStop: Boolean get() = isStopChosen && canStop

    /** For whoever opens the page: it is one for the whole session, and it always opens on the turn. */
    fun showTurn() {
        isStopChosen = false
    }

    /** Only SELECT says the maneuver: mounting the page is not a request to hear it, just the help. */
    override val speech: Flow<List<SpeechRequest>> = scripts.receiveAsFlow().onStart {
        if (navInstruction.value != null) emit(viewScript())
    }

    private fun viewScript(): List<SpeechRequest> = listOf(if (isOnStop) SpeechRequest(SpeechToken.NAV_STOP) else turnHelp())

    private fun turnHelp(): SpeechRequest = SpeechRequest.helpOnly(
        when {
            navInstruction.value == null -> SpeechHelp.LEAVE
            canStop -> SpeechHelp.NAVIGATION
            else -> SpeechHelp.NAVIGATION_WITHOUT_STOP
        }
    )

    override fun helpNow(request: SpeechRequest): SpeechRequest = when {
        request.token == SpeechToken.NAV_STOP -> if (isOnStop) request else turnHelp()
        request.help == SpeechHelp.NAVIGATION || request.help == SpeechHelp.NAVIGATION_WITHOUT_STOP -> turnHelp()
        else -> request
    }

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    /** It shows the turn itself, one press away at most. */
    override val hidesNavigationStrip: Boolean get() = true

    /** With the words of the language the cluster has now. Never kept: it may have another in the next drawing. */
    private fun shownInstruction(): NavInstruction? = navInstruction.value?.let(routeWriter::write)

    override fun render(requestId: Int): ProjectionFrame {
        val instruction =
            shownInstruction() ?: return LiveScreenPresets.navigationStandby(
                requestId = requestId,
                header = copy.resolve(ClusterToken.HEADER_NAVIGATION),
                empty = copy.resolve(ClusterToken.EMPTY_NAVIGATION)
            )
        if (isOnStop) return stopFrame(requestId)
        val maneuverIcon = instruction.maneuver.toProjectionIconId()
        val distanceOrTitle = instruction.distanceFormatted.ifEmpty { instruction.title }
        return LiveScreenPresets.navigation(
            requestId = requestId,
            header = copy.resolve(ClusterToken.HEADER_NAV_SHORT),
            instruction = distanceOrTitle,
            street = instruction.streetName,
            maneuverIcon = maneuverIcon
        )
    }

    /** Nothing in it changes by itself: if it did, the press that stops would be dropped. */
    private fun stopFrame(requestId: Int): ProjectionFrame = ProjectionFrame.MenuScreen(
        requestId = requestId,
        headerBgColorId = ColorId.GREEN,
        headerText = copy.resolve(ClusterToken.HEADER_NAVIGATION),
        headerTextColorId = ColorId.PURE_WHITE,
        bodyBgColorId = ColorId.GREEN_LIGHT,
        upActionIconId = IconId.MENU_ARROW_UP,
        upActionIconTintColorId = ColorId.PURE_BLACK,
        downActionIconId = IconId.MENU_ARROW_DOWN,
        downActionIconTintColorId = ColorId.PURE_BLACK,
        leftActionIconId = IconId.MENU_ARROW_LEFT,
        leftActionIconTintColorId = ColorId.PURE_BLACK,
        rightActionIconId = IconId.MENU_ARROW_RIGHT,
        rightActionIconTintColorId = ColorId.PURE_BLACK,
        contentIconId = IconId.CANCEL,
        contentIconTintColorId = ColorId.PURE_WHITE,
        contentTextLine1 = copy.resolve(ClusterToken.NAV_STOP),
        contentTextColorIdLine1 = ColorId.PURE_WHITE,
        contentTextLine2 = "",
        contentTextColorIdLine2 = null
    )

    /**
     * Repeat stays visible but disabled in standby, which is also the only one with volume.
     *
     * `VOLUME_MUTE` takes `RIGHT` because `LEFT` already carries `BACK`, and the two arrows carry
     * the dedicated volume ids as aliases: `onInput` routes `PREVIOUS` and `VOLUME_UP` to the same
     * `raise()`, so declaring them apart would paint two identical zones.
     */
    override fun mirror(): MirrorPage = mirrorPageOf(
        name,
        render(MIRROR_REQUEST_ID),
        actions = listOf(
            if (isOnStop) {
                MirrorAction(
                    token = MirrorActionToken.STOP_NAVIGATION,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    subject = MirrorActionToken.STOP_NAVIGATION to navInstruction.value?.sourcePackage
                )
            } else {
                MirrorAction(
                    token = MirrorActionToken.REPEAT_MANEUVER,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    enabled = navInstruction.value != null
                )
            },
            MirrorAction(
                token = MirrorActionToken.GO_BACK,
                functionId = FunctionId.BACK,
                slot = MirrorSlot.LEFT
            )
        ) + arrowActions() + MirrorAction(
            token = MirrorActionToken.OPEN_ROOT_MENU,
            functionId = FunctionId.MENU,
            slot = MirrorSlot.HEADER
        ),
        content = shownInstruction()?.takeUnless { isOnStop }?.let {
            MirrorContent.Navigation(
                maneuver = it.maneuver,
                distance = it.distanceFormatted,
                instruction = it.title,
                street = it.streetName,
                eta = it.etaFormatted
            )
        } ?: MirrorContent.Lines
    )

    private fun arrowActions(): List<MirrorAction> = when {
        navInstruction.value == null -> listOf(
            MirrorAction(
                token = MirrorActionToken.VOLUME_UP,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.UP,
                aliases = setOf(FunctionId.VOLUME_UP)
            ),
            MirrorAction(
                token = MirrorActionToken.VOLUME_DOWN,
                functionId = FunctionId.NEXT,
                slot = MirrorSlot.DOWN,
                aliases = setOf(FunctionId.VOLUME_DOWN)
            ),
            MirrorAction(
                token = MirrorActionToken.VOLUME_MUTE,
                functionId = FunctionId.VOLUME_MUTE,
                slot = MirrorSlot.RIGHT
            )
        )

        canStop -> listOf(
            MirrorAction(
                token = MirrorActionToken.CAROUSEL_PREVIOUS,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.UP,
                aliases = setOf(FunctionId.VOLUME_UP)
            ),
            MirrorAction(
                token = MirrorActionToken.CAROUSEL_NEXT,
                functionId = FunctionId.NEXT,
                slot = MirrorSlot.DOWN,
                aliases = setOf(FunctionId.VOLUME_DOWN)
            )
        )

        else -> emptyList()
    }

    /**
     * Guidance that ends takes the choice with it, so the next one starts on its turn. While the stop is on
     * the cluster the distance going down is not drawn: see [stopFrame].
     */
    override val invalidations: Flow<Unit> =
        redrawOn(*listOfNotNull(navInstruction, navigationStop?.available).toTypedArray())
            .onEach { if (!canStop) showTurn() }
            .filter { !isOnStop }

    override fun onInput(functionId: FunctionId): NavigationAction = when (functionId) {
        FunctionId.BACK -> NavigationAction.Pop

        FunctionId.MENU -> NavigationAction.Reset

        FunctionId.SELECT -> if (isOnStop) stopGuidance() else repeatTurn()

        FunctionId.PREVIOUS, FunctionId.VOLUME_UP -> onArrow { it.raise() }

        FunctionId.NEXT, FunctionId.VOLUME_DOWN -> onArrow { it.lower() }

        FunctionId.VOLUME_MUTE -> {
            if (navInstruction.value == null) volumeSource?.toggleMute()
            NavigationAction.None
        }

        else -> NavigationAction.None
    }

    private fun repeatTurn(): NavigationAction {
        navInstruction.value?.let { scripts.trySend(it.maneuverScript()) }
        navigationManager?.repeatManeuver()
        return NavigationAction.None
    }

    private fun stopGuidance(): NavigationAction {
        if (navigationStop?.press() == true) return NavigationAction.Reset
        _cues.tryEmit(Cue.FAILURE)
        return NavigationAction.None
    }

    /** With two views, either arrow goes to the other one. */
    private inline fun onArrow(inStandby: (VolumeSource) -> Unit): NavigationAction {
        if (navInstruction.value == null) volumeSource?.let(inStandby)
        if (!canStop) return NavigationAction.None
        isStopChosen = !isStopChosen
        _cues.tryEmit(Cue.MOVE)
        scripts.trySend(viewScript())
        return NavigationAction.Invalidate
    }

    /**
     * Distance, turn, street; each its own phrase, so a missing one is skipped cleanly. The own route
     * goes as data and never as it was painted: the voice may speak another language.
     */
    private fun NavInstruction.maneuverScript(): List<SpeechRequest> = listOfNotNull(
        route?.let { SpeechArg.RouteHeadline(it.headline) }
            ?: distanceFormatted.ifEmpty { title }.takeIf { it.isNotBlank() }?.let { SpeechArg.Text(it) },
        maneuver.spoken()?.let { SpeechArg.Word(it) },
        route?.detail?.takeIf { it.isNotEmpty() }?.let { SpeechArg.RouteDetail(it) }
            ?: streetName.takeIf { it.isNotBlank() }?.let { SpeechArg.Text(it) }
    ).map { SpeechRequest(SpeechToken.NAV_MANEUVER, it) }

    /** New figures reuse the word of their family: no new phrase for the rider to learn. */
    private fun ManeuverType.spoken(): SpeechWord? = when (this) {
        ManeuverType.STRAIGHT, ManeuverType.DEPART -> SpeechWord.NAV_STRAIGHT
        ManeuverType.TURN_SLIGHT_LEFT, ManeuverType.FORK_LEFT, ManeuverType.RAMP_LEFT -> SpeechWord.NAV_TURN_SLIGHT_LEFT
        ManeuverType.TURN_LEFT -> SpeechWord.NAV_TURN_LEFT
        ManeuverType.TURN_SHARP_LEFT -> SpeechWord.NAV_TURN_SHARP_LEFT
        ManeuverType.TURN_SLIGHT_RIGHT, ManeuverType.FORK_RIGHT, ManeuverType.RAMP_RIGHT -> SpeechWord.NAV_TURN_SLIGHT_RIGHT
        ManeuverType.TURN_RIGHT -> SpeechWord.NAV_TURN_RIGHT
        ManeuverType.TURN_SHARP_RIGHT -> SpeechWord.NAV_TURN_SHARP_RIGHT
        ManeuverType.UTURN, ManeuverType.UTURN_RIGHT -> SpeechWord.NAV_UTURN
        ManeuverType.ROUNDABOUT, ManeuverType.ROUNDABOUT_CW,
        ManeuverType.ROUNDABOUT_EXIT, ManeuverType.ROUNDABOUT_EXIT_CW,
        ManeuverType.ROUNDABOUT_SHARP_RIGHT, ManeuverType.ROUNDABOUT_RIGHT,
        ManeuverType.ROUNDABOUT_SLIGHT_RIGHT, ManeuverType.ROUNDABOUT_STRAIGHT,
        ManeuverType.ROUNDABOUT_SLIGHT_LEFT, ManeuverType.ROUNDABOUT_LEFT,
        ManeuverType.ROUNDABOUT_SHARP_LEFT, ManeuverType.ROUNDABOUT_UTURN,
        ManeuverType.ROUNDABOUT_SHARP_RIGHT_CW, ManeuverType.ROUNDABOUT_RIGHT_CW,
        ManeuverType.ROUNDABOUT_SLIGHT_RIGHT_CW, ManeuverType.ROUNDABOUT_STRAIGHT_CW,
        ManeuverType.ROUNDABOUT_SLIGHT_LEFT_CW, ManeuverType.ROUNDABOUT_LEFT_CW,
        ManeuverType.ROUNDABOUT_SHARP_LEFT_CW, ManeuverType.ROUNDABOUT_UTURN_CW -> SpeechWord.NAV_ROUNDABOUT
        ManeuverType.DESTINATION, ManeuverType.DESTINATION_LEFT, ManeuverType.DESTINATION_RIGHT -> SpeechWord.NAV_DESTINATION
        ManeuverType.MERGE, ManeuverType.UNKNOWN -> null
    }
}
