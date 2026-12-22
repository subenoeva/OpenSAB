package com.opensab.sab.session.input

import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.input.InputSource
import com.opensab.sab.session.ble.GattTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * **Owner: the test that constructs it.** It implements a :sab:session contract, so it is published
 * from that module's testFixtures.
 *
 * Drives handlebar events and dashboard mode transitions from the test body.
 */
class FakeInputDispatcher : InputDispatcher {

    private val _events = MutableSharedFlow<HandlebarEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<HandlebarEvent> = _events.asSharedFlow()

    private val _currentMode = MutableStateFlow(DashboardMode.HU_MODE)
    override val currentMode: StateFlow<DashboardMode> = _currentMode.asStateFlow()

    private val _screenGrant = MutableStateFlow(ScreenGrant.NONE)
    override val screenGrant: StateFlow<ScreenGrant> = _screenGrant.asStateFlow()

    private val _screenHold = MutableStateFlow(ScreenHold())
    override val screenHold: StateFlow<ScreenHold> = _screenHold.asStateFlow()

    private fun grant(next: ScreenGrant) {
        _screenHold.value = _screenHold.value.movedTo(next)
        _screenGrant.value = next
    }

    /** Like the real one, minus the per-session memory: the test decides when it is legitimate. */
    override fun assumeSabMode(): Boolean {
        if (_screenGrant.value != ScreenGrant.NONE) return false
        grant(ScreenGrant.ASSUMED)
        return true
    }

    override suspend fun startListening(transport: GattTransport, scope: CoroutineScope) = Unit

    override fun stopListening() = Unit

    override suspend fun requestSabMode(transport: GattTransport, requestId: Int): Result<Unit> =
        Result.success(Unit)

    /** Every functionId handed to [injectMirrorPress], refusals included. */
    val injectedPresses = mutableListOf<FunctionId>()

    /** A tap delivered the moment it is made. */
    suspend fun injectMirrorPress(functionId: FunctionId, renderToken: Long? = null): Result<Unit> =
        injectMirrorPress(functionId, renderToken, pressedAt = System.nanoTime())

    override suspend fun injectMirrorPress(functionId: FunctionId, renderToken: Long?, pressedAt: Long): Result<Unit> {
        injectedPresses += functionId
        if (_screenGrant.value == ScreenGrant.NONE) {
            return Result.failure(
                IllegalStateException("The cluster has not granted SAB_MODE")
            )
        }
        _events.emit(HandlebarEvent.ButtonPressed(functionId, InputSource.MIRROR, renderToken = renderToken, pressedAt = pressedAt))
        return Result.success(Unit)
    }

    /** Every selection handed to [injectMirrorSelection], refusals included. */
    val injectedSelections = mutableListOf<Int>()

    /** A touch delivered the moment it is made. */
    suspend fun injectMirrorSelection(index: Int, renderToken: Long): Result<Unit> =
        injectMirrorSelection(index, renderToken, pressedAt = System.nanoTime())

    override suspend fun injectMirrorSelection(index: Int, renderToken: Long, pressedAt: Long): Result<Unit> {
        injectedSelections += index
        if (_screenGrant.value == ScreenGrant.NONE) {
            return Result.failure(
                IllegalStateException("The cluster has not granted SAB_MODE")
            )
        }
        _events.emit(HandlebarEvent.ItemSelected(index, renderToken, pressedAt))
        return Result.success(Unit)
    }

    suspend fun enterMode(mode: DashboardMode) {
        _currentMode.value = mode
        grant(
            when {
                mode == DashboardMode.SAB_MODE -> ScreenGrant.CONFIRMED
                _screenGrant.value == ScreenGrant.ASSUMED -> ScreenGrant.ASSUMED
                else -> ScreenGrant.NONE
            }
        )
        _events.emit(HandlebarEvent.ModeChanged(mode))
    }

    suspend fun press(
        functionId: FunctionId,
        source: InputSource = InputSource.HANDLEBAR
    ) {
        _events.emit(HandlebarEvent.ButtonPressed(functionId, source))
    }

    /** Hands over a [press] made earlier: one that waited in the queue behind something slower. */
    suspend fun deliver(press: HandlebarEvent.ButtonPressed) = _events.emit(press)
}
