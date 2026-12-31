package com.opensab.sab.session.projection

import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.runCatchingCancellable
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface ScreenProjector {

    val renderState: StateFlow<RenderState>

    fun start(transport: GattTransport, modeFlow: StateFlow<DashboardMode>, scope: CoroutineScope)
    fun stop()

    suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt>

    /** Shown before the cluster has granted its screen, and never taken for a page of ours. */
    suspend fun showWelcome(frame: ProjectionFrame): Result<Receipt> =
        Result.failure(UnsupportedOperationException("This projector greets nobody"))

    /**
     * Forgets what the cluster is believed to show, so the next base frame is written even if it
     * equals the last one. For the caller that learns the earlier frames may not have been painted.
     */
    fun invalidateShownBase()

    /** The page being written is out of date, so it is not worth asking for its Receipt again. */
    fun supersedeBaseScreen() = Unit

    /** The same for the popup or the strip being written. */
    fun supersedePopUp() = Unit

    suspend fun postPopUp(popUp: QueuedPopUp): Result<Receipt>
    suspend fun dismissActivePopUp(): Result<Unit>

    /**
     * Writes [frame] in the band under the page, where it stays until [clearBottomStrip]: the cluster
     * never takes it down by itself, and a second one replaces the first. The page is left as it was.
     *
     * It is the same slot of the cluster a popup uses, so there is never one of each.
     */
    suspend fun showBottomStrip(frame: ProjectionFrame.PopUp): Result<Receipt>
    suspend fun clearBottomStrip(): Result<Receipt>

    /** Writes [content] in the band under the page, in the place of whatever was there. */
    suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt>

    /** Takes down whatever is in the band. The cluster never does it by itself. */
    suspend fun clearPopUp(): Result<Receipt>

    suspend fun updateActiveIndicators(mask: Int): Result<Receipt>
}

class DefaultScreenProjector(
    private val requestIdGenerator: RequestIdGenerator,
    private val controlPointGateway: ControlPointGateway
) : ScreenProjector {

    private val _renderState = MutableStateFlow<RenderState>(RenderState.Idle)
    override val renderState: StateFlow<RenderState> = _renderState.asStateFlow()

    private var transport: GattTransport? = null
    private var modeFlow: StateFlow<DashboardMode>? = null
    private var scope: CoroutineScope? = null

    private var currentBaseFrame: ProjectionFrame? = null

    /**
     * What the cluster is showing as the base screen, as written minus the requestId, and the
     * Receipt it got. Null whenever that is not known: before the first frame, after a failed write,
     * across a popup and outside SAB_MODE.
     */
    private var shownBase: ByteArray? = null
    private var shownBaseReceipt: Receipt? = null

    /**
     * Bumped every time [shownBase] is forgotten. A base frame records itself as shown only if
     * nothing forgot it while it waited for its Receipt: a popup or a mode change in that window
     * means the cluster is no longer showing it.
     */
    private var shownBaseGeneration = 0L
    private var activePopUp: QueuedPopUp? = null

    /** Something that covers the page was sent and nothing has been confirmed in its place since. */
    private var mayBeCovered = false
    private var modeObserverJob: Job? = null

    override fun start(
        transport: GattTransport,
        modeFlow: StateFlow<DashboardMode>,
        scope: CoroutineScope
    ) {
        stop()
        this.transport = transport
        this.modeFlow = modeFlow
        this.scope = scope

        Log.i("Starting ScreenProjector engine")

        modeObserverJob = scope.launch {
            controlPointGateway.start(transport, scope)
            modeFlow.collect { mode ->
                Log.d("DashboardMode changed to: $mode")
                if (mode != DashboardMode.SAB_MODE) forgetShownBase()
            }
        }
    }

    override fun stop() {
        modeObserverJob?.cancel()
        modeObserverJob = null
        controlPointGateway.clear()
        _renderState.value = RenderState.Idle
        currentBaseFrame = null
        forgetShownBase()
        activePopUp = null
        mayBeCovered = false
        transport = null
        scope = null
    }

    override fun invalidateShownBase() = forgetShownBase()

    override fun supersedeBaseScreen() = controlPointGateway.supersede(CommandId.MYSTERY_BOX)

    override fun supersedePopUp() = controlPointGateway.supersede(CommandId.POP_UP)

    override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> = runCatchingCancellable {
        val currentTransport =
            transport ?: throw IllegalStateException("ScreenProjector is not started")

        val payload = frame.encode()
        val content = payload.withoutRequestId()
        val shownReceipt = shownBaseReceipt
        if (shownReceipt != null && shownBase.contentEquals(content)) {
            Log.v("Base screen frame unchanged, not writing it again (requestId=%d)", frame.requestId)
            currentBaseFrame = frame
            _renderState.value = RenderState.Projecting(baseFrame = frame, activePopUp = activePopUp, popUp = shownPopUp)
            return@runCatchingCancellable shownReceipt
        }
        frame.logStructure()

        forgetShownBase()
        val generation = shownBaseGeneration
        val receipt = controlPointGateway.dispatch(
            transport = currentTransport,
            commandId = frame.commandId,
            requestId = frame.requestId,
            payload = payload
        )

        if (generation == shownBaseGeneration) {
            shownBase = content
            shownBaseReceipt = receipt
        }
        currentBaseFrame = frame
        _renderState.value = RenderState.Projecting(baseFrame = frame, activePopUp = activePopUp, popUp = shownPopUp)
        receipt
    }

    /**
     * Written once whatever the retry policy says of its command: the request that follows it is the one
     * that matters, and the session may be waiting for both to open.
     */
    override suspend fun showWelcome(frame: ProjectionFrame): Result<Receipt> = runCatchingCancellable {
        val currentTransport =
            transport ?: throw IllegalStateException("ScreenProjector is not started")
        val payload = frame.encode()
        frame.logStructure()
        forgetShownBase()
        controlPointGateway.dispatchOnce(
            transport = currentTransport,
            commandId = frame.commandId,
            requestId = frame.requestId,
            payload = payload,
            timeout = WELCOME_WINDOW
        )
    }

    override suspend fun postPopUp(popUp: QueuedPopUp): Result<Receipt> = runCatchingCancellable {
        val currentTransport =
            transport ?: throw IllegalStateException("ScreenProjector is not started")

        val reqId = requestIdGenerator.nextId()
        // The buttons belong to the popup, not to this method: a navigation alert must not be
        // painted "hang up / answer". The tint and the background follow the side: NEGATIVE on the
        // left, POSITIVE on the right. A side the popup leaves out writes IC_NONE, and the encoder
        // then omits the whole block.
        val popUpFrame = ProjectionFrame.PopUp(
            requestId = reqId,
            bgColorId = ColorId.PURE_BLACK,
            iconId = if (popUp.iconVisible) popUp.icon else IconId.IC_NONE,
            iconTintColorId = ColorId.PURE_WHITE.takeIf { popUp.iconVisible },
            text = popUp.message,
            textColorId = ColorId.PURE_WHITE.takeIf { popUp.message.isNotEmpty() },
            leftActionIconId = popUp.leftActionIcon ?: IconId.IC_NONE,
            leftActionIconTintColorId = popUp.leftActionIcon?.let { ColorId.NEGATIVE },
            leftActionBgColorId = popUp.leftActionIcon?.let { ColorId.NEGATIVE },
            rightActionIconId = popUp.rightActionIcon ?: IconId.IC_NONE,
            rightActionIconTintColorId = popUp.rightActionIcon?.let { ColorId.POSITIVE },
            rightActionBgColorId = popUp.rightActionIcon?.let { ColorId.POSITIVE }
        )

        val payload = popUpFrame.encode()
        forgetShownBase()
        popUpFrame.logStructure()

        val receipt = controlPointGateway.dispatch(
            transport = currentTransport,
            commandId = popUpFrame.commandId,
            requestId = popUpFrame.requestId,
            payload = payload
        )

        activePopUp = popUp
        val base = currentBaseFrame ?: popUpFrame
        _renderState.value = RenderState.Projecting(baseFrame = base, activePopUp = popUp)

        // The auto-dismiss watchdog of `popUp.duration` belongs to the modal layer
        // (com.opensab.cluster.PopupManager), which owns the priority queue and the retained page.
        // A timer here would dismiss the modal behind its back.
        receipt
    }

    override suspend fun dismissActivePopUp(): Result<Unit> = runCatchingCancellable {
        activePopUp = null
        forgetShownBase()

        val currentTransport = transport
        if (currentTransport != null) {
            val dismissFrame = ProjectionFrame.DismissModal(requestId = requestIdGenerator.nextId())
            val payload = dismissFrame.encode()
            dismissFrame.logStructure()
            controlPointGateway.dispatch(
                transport = currentTransport,
                commandId = dismissFrame.commandId,
                requestId = dismissFrame.requestId,
                payload = payload
            )
        }

        val base = currentBaseFrame
        if (base != null) {
            _renderState.value = RenderState.Projecting(baseFrame = base, activePopUp = null)
        } else {
            _renderState.value = RenderState.Idle
        }
    }

    override suspend fun showBottomStrip(frame: ProjectionFrame.PopUp): Result<Receipt> = writeAside(frame)

    override suspend fun clearBottomStrip(): Result<Receipt> =
        writeAside(ProjectionFrame.DismissModal(requestId = requestIdGenerator.nextId()))

    /** Writes a frame that lives beside the page, so [currentBaseFrame] and [renderState] stay as they are. */
    private suspend fun writeAside(frame: ProjectionFrame): Result<Receipt> = runCatchingCancellable {
        val currentTransport =
            transport ?: throw IllegalStateException("ScreenProjector is not started")
        val payload = frame.encode()
        frame.logStructure()
        controlPointGateway.dispatch(
            transport = currentTransport,
            commandId = frame.commandId,
            requestId = frame.requestId,
            payload = payload
        )
    }

    override suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt> = runCatchingCancellable {
        val frame = content.toFrame(requestIdGenerator.nextId())
        if (function.coversPage || mayBeCovered) forgetShownBase()
        if (function.coversPage) mayBeCovered = true
        val receipt = writeAside(frame).getOrThrow()
        if (!function.coversPage) mayBeCovered = false
        val base = currentBaseFrame ?: frame.takeIf { function.coversPage }
        if (base != null) {
            _renderState.value = RenderState.Projecting(baseFrame = base, popUp = content.takeIf { function.coversPage })
        }
        receipt
    }

    override suspend fun clearPopUp(): Result<Receipt> = runCatchingCancellable {
        if (mayBeCovered) forgetShownBase()
        val receipt = writeAside(ProjectionFrame.DismissModal(requestId = requestIdGenerator.nextId())).getOrThrow()
        mayBeCovered = false
        _renderState.value = currentBaseFrame?.let { RenderState.Projecting(baseFrame = it) } ?: RenderState.Idle
        receipt
    }

    private fun PopUpContent.toFrame(requestId: Int) = ProjectionFrame.PopUp(
        requestId = requestId,
        bgColorId = background,
        iconId = icon,
        iconTintColorId = ColorId.PURE_WHITE.takeIf { icon != IconId.IC_NONE },
        text = text,
        textColorId = ColorId.PURE_WHITE,
        leftActionIconId = if (left != null) IconId.POPUP_ARROW_LEFT else IconId.IC_NONE,
        leftActionIconTintColorId = left?.let { ColorId.PURE_BLACK },
        leftActionContentIconId = left?.content,
        leftActionContentIconTintColorId = left?.let { ColorId.PURE_WHITE },
        leftActionBgColorId = left?.background,
        rightActionIconId = if (right != null) IconId.POPUP_ARROW_RIGHT else IconId.IC_NONE,
        rightActionIconTintColorId = right?.let { ColorId.PURE_BLACK },
        rightActionContentIconId = right?.content,
        rightActionContentIconTintColorId = right?.let { ColorId.PURE_WHITE },
        rightActionBgColorId = right?.background
    )

    /**
     * Queues [payload] and writes it as soon as the wire is free.
     *
     * No second projection frame may be written until the one in flight has been acknowledged or its
     * watchdog has expired. Serialized by [ControlPointGateway].
     */
    override suspend fun updateActiveIndicators(mask: Int): Result<Receipt> = runCatchingCancellable {
        val currentTransport =
            transport ?: throw IllegalStateException("ScreenProjector is not started")

        val frame = ProjectionFrame.ActiveIndicators(
            requestId = requestIdGenerator.nextId(),
            indicatorMask = mask
        )
        val payload = frame.encode()
        frame.logStructure()

        // The status bar lives on top of whatever page is mounted, so neither currentBaseFrame nor
        // renderState change here.
        controlPointGateway.dispatch(
            transport = currentTransport,
            commandId = frame.commandId,
            requestId = frame.requestId,
            payload = payload
        )
    }

    private val shownPopUp: PopUpContent? get() = (_renderState.value as? RenderState.Projecting)?.popUp

    private fun forgetShownBase() {
        shownBase = null
        shownBaseReceipt = null
        shownBaseGeneration++
    }

    /** Byte 1 of every frame is its requestId, the one byte a repaint always changes. */
    private fun ByteArray.withoutRequestId(): ByteArray = copyOf().also { if (it.size > 1) it[1] = 0 }

    private companion object {
        val WELCOME_WINDOW = 2.seconds
    }
}

private fun ProjectionFrame.logStructure() {
    when (this) {
        is ProjectionFrame.LiveScreen -> logScreen(contentIconId, bodyBgColorId, headerText, contentTextLine1, contentTextLine2)
        is ProjectionFrame.MenuScreen -> logScreen(contentIconId, bodyBgColorId, headerText, contentTextLine1, contentTextLine2)
        is ProjectionFrame.PopUp -> Log.d(
            "PopUp requestId=%d icon=%s bg=%s lineBytes=%d", requestId, iconId, bgColorId, text.byteCount()
        )
        is ProjectionFrame.ActiveIndicators -> Log.d("ActiveIndicators requestId=%d mask=0x%02X", requestId, indicatorMask)
        is ProjectionFrame.DismissModal -> Log.d("DismissModal requestId=%d", requestId)
        is ProjectionFrame.RequestSabMode -> Log.d("RequestSabMode requestId=%d", requestId)
    }
}

private fun ProjectionFrame.logScreen(icon: IconId, bg: ColorId, header: String?, first: String?, second: String?) {
    Log.d(
        "%s requestId=%d icon=%s bg=%s headerBytes=%d lineBytes=%d,%d",
        this::class.simpleName, requestId, icon, bg, header.byteCount(), first.byteCount(), second.byteCount()
    )
}

private fun String?.byteCount() = this?.encodeToByteArray()?.size ?: 0
