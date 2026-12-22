package com.opensab.cluster.safety

import com.opensab.cluster.InterruptSource
import com.opensab.cluster.PageProvider
import com.opensab.sab.protocol.input.HandlebarEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Highest-priority [InterruptSource] that claims the cluster whenever [CrashAlertController] is
 * not [CrashAlertState.Idle]. The claim changes only on mount and withdrawal.
 * The page owns redraws while it is mounted.
 *
 * It takes presses the moment they are received, so an alert hears them before its page is mounted,
 * while the tachometer owns the screen and while the engine waits for the cluster. The page itself
 * therefore cancels nothing: a press that gets as far as the page belonged to no alert.
 */
class CrashInterruptSource(
    private val controller: CrashAlertController,
    pageFactory: () -> PageProvider = { CrashCountdownPageProvider(controller, cancelsOnInput = false) },
) : InterruptSource {

    private val page: PageProvider by lazy(pageFactory)

    override val interrupting: Flow<PageProvider?> = controller.state.map { state ->
        if (state is CrashAlertState.Idle) null else page
    }.distinctUntilChanged()

    override fun takePress(press: HandlebarEvent.ButtonPressed): Boolean = controller.takePress(press)
}
