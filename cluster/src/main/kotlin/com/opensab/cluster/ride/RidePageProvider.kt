package com.opensab.cluster.ride

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import kotlin.time.Duration.Companion.seconds

/** What the actions page did, told to the ride page because the other one is gone by then. */
enum class RideNotice { SPOT_MARKED, RIDE_ENDED, NOTHING_TO_SAVE }

/**
 * The ride being recorded: its figures, and pausing, resuming or starting it from the handlebar.
 *
 * `BACK` does not leave this page, it is the key of the ride. What it does changes with the ride, and
 * the ride can stop by itself, so its action says what the cluster must have shown for a press to
 * count: see [backAction].
 */
class RidePageProvider(
    private val controller: RideController,
    private val settings: StateFlow<RideSettings>,
    private val copy: ClusterTextResolver,
    private val figures: RideFigures,
    private val volumeSource: VolumeSource?,
    private val actionsPageFactory: (segmentId: String, onDone: (RideNotice) -> Unit) -> PageProvider,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : WorkingPage {

    override val name: String = "RidePage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    /** What the last frame for the cluster was drawn with. The mirror only reads, so it does not count. */
    private var projected: RideFace? = null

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
            ?.let { NavigationAction.Next(actionsPageFactory(it) { }) }
            ?: NavigationAction.None

        FunctionId.PREVIOUS, FunctionId.NEXT -> NavigationAction.Invalidate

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
            RideIntent.PAUSE -> controller.pause()
            RideIntent.RESUME -> controller.resume()
            RideIntent.START -> controller.startNew()
            null -> return NavigationAction.None
        }
        return NavigationAction.Invalidate
    }

    /** With the log turned off, the entry this page was opened from is gone. */
    override suspend fun work(): NavigationAction {
        settings.first { !it.enabled }
        return NavigationAction.Reset
    }

    private companion object {
        val CLOCK_PULSE = 5.seconds
    }
}
