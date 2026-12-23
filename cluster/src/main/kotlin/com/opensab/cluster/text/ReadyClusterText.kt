package com.opensab.cluster.text

import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The words of the pages that claim the screen on their own, already in memory when they are drawn.
 *
 * [resolve] never asks [source]: whatever it throws and however long it takes, the page goes up, in
 * English for the words that are not there. They are read on [scope], when this is created and on every
 * [refresh], and a change shows in [words] so that the page on screen is drawn again.
 */
class ReadyClusterText(
    private val source: ClusterTextResolver,
    scope: CoroutineScope,
) : ClusterTextResolver {

    private val _words = MutableStateFlow(IN_ENGLISH)

    val words: StateFlow<Map<ClusterToken, String>> = _words.asStateFlow()

    /** Conflated: any number of requests during a read are one more read. */
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        refresh()
        scope.launch {
            for (request in requests) _words.value = IN_ENGLISH.mapValues { (token, inEnglish) -> read(token) ?: inEnglish }
        }
    }

    override fun resolve(token: ClusterToken): String = _words.value[token] ?: error("$token is not among the words kept ready")

    /** The language may have changed. Returns at once. */
    fun refresh() {
        requests.trySend(Unit)
    }

    /** [Throwable] and not a narrower type: nothing that goes wrong with a word may reach the alert. */
    private fun read(line: ClusterToken): String? = try {
        source.resolve(line).ifBlank { null }
    } catch (failure: Throwable) {
        Log.w(failure, "No words for %s: it is said in English", line)
        null
    }

    companion object {
        /** The words kept ready, and what is said without a translation. */
        internal val IN_ENGLISH: Map<ClusterToken, String> = mapOf(
            ClusterToken.CRASH_DETECTED to "Crash detected",
            ClusterToken.CRASH_CANCEL to "Cancel?",
            ClusterToken.CRASH_SENDING to "Sending SOS",
            ClusterToken.CRASH_SENT to "SOS Sent",
            ClusterToken.CRASH_FAILED to "SOS Failed",
            ClusterToken.CRASH_RETRYING to "Retrying",
            ClusterToken.CRASH_UNCONFIRMED to "SOS Sent?",
            ClusterToken.CRASH_TEST to "Test",
            ClusterToken.HEADER_GARAGE to "Garage",
            ClusterToken.GARAGE_OPEN to "Open?",
            ClusterToken.GARAGE_DONE to "Done",
            ClusterToken.GARAGE_FAILED to "Failed",
            ClusterToken.GARAGE_UNCERTAIN to "Check the door",
        )
    }
}
