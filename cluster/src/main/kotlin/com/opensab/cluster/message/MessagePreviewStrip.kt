package com.opensab.cluster.message

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.StripOrder
import com.opensab.cluster.strip.StripStage
import com.opensab.cluster.strip.TransientStrip
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Each new message, for a moment. It only looks: the message stays unread, nobody hears of it and the page on
 * the cluster goes on as it was.
 *
 * Apps post again what they had posted, and the source forgets what it has seen when a thread is retired or a
 * session ends. So the last version of each thread is kept here, in memory only and for as long as the process
 * lasts, and it is fed with the setting off and without room as well.
 */
class MessagePreviewStrip(
    private val choices: StateFlow<IdleStripChoices>,
    private val message: StateFlow<MessageInfo?>,
    stage: StateFlow<StripStage>,
    capabilities: StateFlow<VehicleCapabilities>,
    band: PopUpBand,
    private val copy: ClusterTextResolver
) {
    private val strip = TransientStrip(
        PopUpFunction.MESSAGE_PREVIEW, band, stage, capabilities,
        choice = { choices.value.message.version }
    )
    private var job: Job? = null

    /** The body and the time of the last message of each thread, the one heard of longest ago first. */
    private val seen = LinkedHashMap<String, Pair<String, Long>>()

    fun start(scope: CoroutineScope) {
        if (job != null) return
        // Of this session: an order left from the one before is for nobody.
        val orders = Channel<StripOrder?>(Channel.CONFLATED)
        job = scope.launch {
            launch { orders.receiveAsFlow().collectLatest { if (it == null) strip.drop() else strip.show(it, SHOWN_FOR) } }
            launch { choices.map { it.message }.distinctUntilChanged().collect { orders.trySend(null) } }
            var isOld = true
            message.collect { message ->
                when {
                    message == null -> orders.trySend(null)
                    // One that was there before anyone was looking is only to be remembered.
                    isNews(message) && !isOld -> orderOf(message)?.let { orders.trySend(it) }
                }
                isOld = false
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        strip.drop()
    }

    /** Null when it is not to be shown, now or later. */
    private fun orderOf(message: MessageInfo): StripOrder? {
        // First of all, so that whatever changes from here on is seen as a change.
        val seal = strip.seal() ?: return null
        val mode = choices.value.message.value
        if (mode == MessagePreviewMode.OFF) return null
        val text = messagePreviewText(message, mode, copy.resolve(ClusterToken.HEADER_MESSAGES))
        return StripOrder(LiveScreenPresets.messagePreviewStrip(text), seal)
    }

    /** The same text at a later time is another message: people write "ok" twice. */
    private fun isNews(message: MessageInfo): Boolean {
        val thread = message.notificationKey ?: message.sender
        val version = message.body to message.timestamp
        // Taken out and put back, so that it is the last one to be forgotten.
        val last = seen.remove(thread)
        val isNews = last == null || (version != last && message.timestamp >= last.second)
        seen[thread] = if (isNews) version else last
        if (seen.size > THREADS) seen.remove(seen.keys.first())
        return isNews
    }

    private companion object {
        val SHOWN_FOR = 6.seconds
        const val THREADS = 64
    }
}
