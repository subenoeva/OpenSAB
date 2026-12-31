package com.opensab.cluster.indicators

import com.opensab.cluster.speech.ListeningTarget
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * While the microphone is open, blinks the bit of what the rider is being asked for: a cluster that
 * takes no pages has no other way to say it. One that does shows the page, and nothing blinks.
 *
 * It overrides the bit and never sets it, so what a call or a message lit in the meantime is there when
 * the listen ends.
 */
class ListeningBlink(
    private val target: StateFlow<ListeningTarget?>,
    private val capabilities: StateFlow<VehicleCapabilities>,
    private val publisher: ActiveIndicatorsPublisher,
    private val period: Duration = 500.milliseconds
) : IndicatorTranslator {

    override val name: String = "listening"

    override fun start(scope: CoroutineScope) {
        scope.launch {
            combine(target, capabilities) { target, caps -> target?.indicator?.takeUnless { caps.supportsPages } }
                .distinctUntilChanged()
                .collectLatest { indicator -> if (indicator != null) scope.blink(indicator) }
        }
    }

    /**
     * Every write runs on the session and not here: the end of the listen must not cut one halfway,
     * or the publisher would believe in a mask the cluster does not show. The end of the session does.
     */
    private suspend fun CoroutineScope.blink(indicator: ActiveIndicator) {
        var writing: Job? = null
        var lit = false
        try {
            while (true) {
                // A cluster slower than the period loses turns, and they do not pile up behind it.
                if (writing?.isActive != true) {
                    lit = !lit
                    writing = write(indicator, lit)
                }
                delay(period)
            }
        } finally {
            withContext(NonCancellable) {
                writing?.join()
                write(indicator, null).join()
            }
        }
    }

    private fun CoroutineScope.write(indicator: ActiveIndicator, visible: Boolean?): Job =
        launch(start = CoroutineStart.UNDISPATCHED) { publisher.override(indicator, visible) }
}
