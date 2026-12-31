package com.opensab.cluster.speech

import com.opensab.cluster.PopUpBand
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Says that the microphone is open on a cluster that takes popups and no pages. With pages, the one that
 * listens says it; with neither, `ListeningBlink` does.
 *
 * It is the only one that shows and withdraws [PopUpFunction.VOICE_INPUT] because of a listen.
 */
class VoicePopUpSource(
    private val target: StateFlow<ListeningTarget?>,
    private val capabilities: StateFlow<VehicleCapabilities>,
    private val band: PopUpBand,
    private val copy: ClusterTextResolver
) {

    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch {
            combine(target, capabilities) { target, capabilities ->
                target != null && capabilities.supportsModals && !capabilities.supportsPages
            }.distinctUntilChanged().collect { isListening ->
                if (isListening) {
                    val text = copy.resolve(ClusterToken.NAV_VOICE_LISTENING)
                    band.show(PopUpFunction.VOICE_INPUT, PopUpContent(text, ColorId.GREY_LIGHT))
                } else {
                    band.withdraw(PopUpFunction.VOICE_INPUT)
                }
            }
        }
    }

    fun stop() {
        val running = job ?: return
        running.cancel()
        job = null
        band.withdraw(PopUpFunction.VOICE_INPUT)
    }
}
