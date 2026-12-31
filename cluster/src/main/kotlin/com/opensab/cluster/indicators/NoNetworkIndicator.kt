package com.opensab.cluster.indicators

import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * NO_NETWORK is lit once the phone has been [grace] without a network: a tunnel or a change of cell
 * is not worth telling. It goes out as soon as there is one.
 *
 * Only the wait is ever cancelled. A write cut halfway would leave the publisher believing in a mask
 * the cluster does not show.
 */
class NoNetworkIndicator(
    private val isOnline: StateFlow<Boolean>,
    private val publisher: ActiveIndicatorsPublisher,
    /**
     * While the session opens nothing is written that a phone with a network would not write. The
     * wait starts when it ends, so the bit does not race the first page either.
     */
    private val opening: Flow<Boolean> = flowOf(false),
    private val grace: Duration = 3.seconds
) : IndicatorTranslator {

    override val name: String = "network"

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun start(scope: CoroutineScope) {
        scope.launch {
            combine(isOnline, opening) { online, open -> !online && !open }
                .distinctUntilChanged()
                .transformLatest { missing ->
                    if (missing) delay(grace)
                    emit(missing)
                }
                .collect { publisher.set(ActiveIndicator.NO_NETWORK, it) }
        }
    }
}
