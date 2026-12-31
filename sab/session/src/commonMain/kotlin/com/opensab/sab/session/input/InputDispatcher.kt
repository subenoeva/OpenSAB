package com.opensab.sab.session.input

import com.opensab.logging.Log
import com.opensab.sab.session.SessionLock
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.ble.GattIds as SabGattUuids
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.FunctionNotificationParser
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.coroutines.runCatchingCancellable
import com.opensab.sab.session.projection.ControlPointGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

interface InputDispatcher {

    val events: SharedFlow<HandlebarEvent>

    /** The mode the BTU last notified. Only a FunctionNotification changes it. */
    val currentMode: StateFlow<DashboardMode>

    val hasGrantedThisSession: Boolean
        get() = currentMode.value == DashboardMode.SAB_MODE

    /** What the engine projects by. Equal to [currentMode] unless [assumeSabMode] was called. */
    val screenGrant: StateFlow<ScreenGrant>

    /** [screenGrant], and which time round it is. A loss is counted as its notification is read. */
    val screenHold: StateFlow<ScreenHold>

    /**
     * Lets the engine project although no 0x09 arrived. Refused, returning false, once the BTU has
     * granted SAB_MODE in this session: after that the screen is wherever the rider left it.
     *
     * A HU_MODE notification does not undo it, because the assumption is made against a BTU that is
     * already saying HU_MODE. It ends with a 0x09, which confirms it, or with the session.
     */
    fun assumeSabMode(): Boolean

    suspend fun startListening(transport: GattTransport, scope: CoroutineScope)

    /** With [recovering], a HU_MODE left over from the session that was lost does not take the screen away. */
    suspend fun startListening(transport: GattTransport, scope: CoroutineScope, recovering: Boolean) =
        startListening(transport, scope)

    fun stopListening()

    /**
     * Writes [0x0A, requestId]. Nothing is discarded while it is in flight: the HU_MODE the BTU pushes
     * on subscription arrives then, and it is the cluster's current mode, delivered as state.
     */
    suspend fun requestSabMode(transport: GattTransport, requestId: Int): Result<Unit>

    /**
     * Emits a synthetic press from the in-app mirror. Refused while [screenGrant] is
     * [ScreenGrant.NONE].
     *
     * The press enters through the same [events] flow a handlebar notification does, and has
     * the same effect — which is what makes divergence between the app and the cluster impossible by
     * construction rather than by discipline. The one difference is that the engine can refuse it: when
     * what was drawn under the finger is no longer there, and where a plain touch is not enough, which is
     * cancelling a crash alert and opening a door.
     *
     * @param renderToken the drawing the touch was made on. Without one it is about nothing, and dropped.
     * @param pressedAt when the finger touched the phone; see [HandlebarEvent.ButtonPressed.pressedAt].
     *   Without a default on purpose: the moment of this call is the wrong answer.
     */
    suspend fun injectMirrorPress(functionId: FunctionId, renderToken: Long? = null, pressedAt: Long): Result<Unit>

    /**
     * Emits a direct selection from the in-app mirror: entry [index] of the list painted by the
     * frame [renderToken] names, touched at [pressedAt] as in [injectMirrorPress]. Refused, like it,
     * while [screenGrant] is [ScreenGrant.NONE].
     */
    suspend fun injectMirrorSelection(index: Int, renderToken: Long, pressedAt: Long): Result<Unit>
}

class DefaultInputDispatcher(
    private val controlPointGateway: ControlPointGateway,
    private val timeSource: TimeSource = TimeSource.Monotonic
) : InputDispatcher {

    private val _events = MutableSharedFlow<HandlebarEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<HandlebarEvent> = _events.asSharedFlow()

    private val _currentMode = MutableStateFlow(DashboardMode.HU_MODE)
    override val currentMode: StateFlow<DashboardMode> = _currentMode.asStateFlow()

    private val _screenGrant = MutableStateFlow(ScreenGrant.NONE)
    override val screenGrant: StateFlow<ScreenGrant> = _screenGrant.asStateFlow()

    private val _screenHold = MutableStateFlow(ScreenHold())
    override val screenHold: StateFlow<ScreenHold> = _screenHold.asStateFlow()

    /**
     * Sole writer of the grant. Called from three places, all under [grantLock]: the notification
     * collector, [assumeSabMode] and [stopListening].
     */
    private fun publish(next: ScreenOwnership) {
        ownership = next
        _screenHold.value = next.hold
        _screenGrant.value = next.hold.grant
    }

    private val grantLock = SessionLock()
    private var ownership = ScreenOwnership()
    override val hasGrantedThisSession: Boolean
        get() = grantLock.guarded { ownership.hasGrantedThisSession }

    private var listeningJob: Job? = null

    override suspend fun startListening(transport: GattTransport, scope: CoroutineScope) =
        startListening(transport, scope, recovering = false)

    override suspend fun startListening(transport: GattTransport, scope: CoroutineScope, recovering: Boolean) {
        stopListening()
        Log.i("Starting handlebar input listening loop on FunctionNotification")
        controlPointGateway.start(transport, scope)

        val armed = CompletableDeferred<Unit>()
        val job = scope.launch {
            var lateHu: LateHuGuard? = null
            try {
                transport.observeNotifications(
                    serviceUuid = SabGattUuids.SERVICE_DATA_COMM,
                    characteristicUuid = SabGattUuids.CHAR_FUNCTION_NOTIFICATION,
                    onSubscriptionArmed = {
                        if (recovering) lateHu = LateHuGuard(timeSource)
                        armed.complete(Unit)
                    }
                ).collect { payload ->
                    val event = FunctionNotificationParser.parse(payload)
                    if (event != null) {
                        // The event's toString() is a data class dump; this line is the one meant to be counted.
                        if (event is HandlebarEvent.ButtonPressed) Log.i("Handlebar press %s", event.functionId)
                        Log.d("Received handlebar event: $event")
                        if (event is HandlebarEvent.ModeChanged) {
                            if (lateHu?.swallows(event.mode) == true) {
                                Log.i("Ignoring a HU_MODE left over from the session that lost its link")
                                return@collect
                            }
                            _currentMode.value = event.mode
                            onModeNotified(event.mode)
                        }
                        _events.tryEmit(event)
                    } else {
                        Log.w("Unrecognized notification payload: %s", payload.joinToString(" ") { it.toHexString().uppercase() })
                    }
                }
            } catch (e: Throwable) {
                if (e.isCancellationOfTheCaller()) {
                    Log.d("FunctionNotification observation cancelled")
                    throw e
                }
                Log.w(e, "FunctionNotification observation failed")
                if (!armed.isCompleted) {
                    armed.completeExceptionally(e)
                }
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && !armed.isCompleted) {
                armed.completeExceptionally(cause)
            }
        }
        listeningJob = job
        try {
            withTimeout(2.seconds) { armed.await() }
        } catch (e: Throwable) {
            job.cancel()
            listeningJob = null
            throw e
        }
    }

    override fun stopListening() {
        listeningJob?.cancel()
        listeningJob = null
        // Session over: this dispatcher is a @Singleton, so a retained SAB_MODE would leak into the
        // next connection and make SabModeWatchdog never fire against a cluster that granted nothing
        // this session. No screen ownership without a live session.
        _currentMode.value = DashboardMode.HU_MODE
        grantLock.guarded {
            publish(ownership.stopped())
        }
    }

    private fun onModeNotified(mode: DashboardMode) = grantLock.guarded {
        if (ownership.hold.grant == ScreenGrant.ASSUMED) {
            when (mode) {
                DashboardMode.SAB_MODE ->
                    Log.i("0x09 arrived after projecting without it: the assumed grant is now confirmed")
                DashboardMode.HU_MODE ->
                    Log.i("HU_MODE notified while projecting without a 0x09: keeping the assumed grant")
            }
        }
        publish(ownership.onMode(mode))
    }

    override fun assumeSabMode(): Boolean = grantLock.guarded {
        val next = ownership.assume()
        if (next == null) {
            Log.i("Not assuming SAB_MODE: the BTU already granted it in this session")
            return false
        }
        Log.w("Assuming SAB_MODE without a 0x09: frames will be written to a cluster that reported HU_MODE")
        publish(next)
        true
    }

    override suspend fun requestSabMode(transport: GattTransport, requestId: Int): Result<Unit> = runCatchingCancellable {
        Log.i("Proactively requesting SAB_MODE from BTU [requestId=$requestId]")
        val payload = byteArrayOf(0x0A.toByte(), (requestId and 0xFF).toByte())
        controlPointGateway.dispatch(
            transport = transport,
            commandId = CommandId.REQUEST_SAB_MODE,
            requestId = requestId,
            payload = payload
        )
        // The Receipt acknowledges the command, never the handover. The cluster keeps the
        // screen until it says otherwise with a MODE_SAB (0x09) FunctionNotification, the single
        // source of truth for the mode.
        Log.i(
            "BTU acknowledged REQUEST_SAB_MODE [requestId=%d]; still HU_MODE until a 0x09 notification arrives",
            requestId
        )
    }

    /**
     * The third of three guards for the same case: the UI disables the zones and
     * [com.opensab.cluster.BaseStateManager] already drops presses outside SAB_MODE. It stays
     * because the failure it prevents — a frame written while the cluster paints the native
     * tachometer — is not observable from the app.
     */
    override suspend fun injectMirrorPress(functionId: FunctionId, renderToken: Long?, pressedAt: Long): Result<Unit> =
        injectFromMirror("press $functionId") {
            HandlebarEvent.ButtonPressed(functionId, InputSource.MIRROR, renderToken = renderToken, pressedAt = pressedAt)
        }

    override suspend fun injectMirrorSelection(index: Int, renderToken: Long, pressedAt: Long): Result<Unit> =
        injectFromMirror("selection $index") { HandlebarEvent.ItemSelected(index, renderToken, pressedAt) }

    private suspend inline fun injectFromMirror(what: String, event: () -> HandlebarEvent): Result<Unit> {
        if (_screenGrant.value == ScreenGrant.NONE) {
            Log.w("Refusing mirror %s: the cluster has not granted SAB_MODE", what)
            return Result.failure(
                IllegalStateException("Cannot inject $what: the cluster has not granted SAB_MODE")
            )
        }
        Log.d("Injecting mirror %s", what)
        _events.emit(event())
        return Result.success(Unit)
    }
}

