package com.opensab.cluster.safety

import com.opensab.cluster.InterruptSource
import com.opensab.cluster.PageProvider
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.sab.protocol.input.HandlebarEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * Highest-priority [InterruptSource] that claims the cluster whenever [CrashAlertController] is
 * not [CrashAlertState.Idle]. The claim changes only on mount and withdrawal.
 * The page owns redraws while it is mounted.
 *
 * It takes presses the moment they are received, so an alert hears them before its page is mounted,
 * while the tachometer owns the screen and while the engine waits for the cluster.
 */
class CrashInterruptSource(
    private val controller: CrashAlertController,
    private val copy: ReadyClusterText,
    pageFactory: () -> PageProvider = { CrashCountdownPageProvider(controller, copy) },
) : InterruptSource {

    private val page: PageProvider by lazy(pageFactory)

    override val interrupting: Flow<PageProvider?> = controller.state.map { state ->
        if (state is CrashAlertState.Idle) null else page
    }.distinctUntilChanged().onEach { claim ->
        // A second chance for words that could not be read before. The page does not wait for them.
        if (claim != null) copy.refresh()
    }

    override fun takePress(press: HandlebarEvent.ButtonPressed): Boolean =
        controller.takePress(press)
}
