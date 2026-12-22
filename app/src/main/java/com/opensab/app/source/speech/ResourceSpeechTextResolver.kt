package com.opensab.app.source.speech

import android.content.Context
import android.content.res.Resources
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.flow.StateFlow

/**
 * [SpeechTextResolver] over `Context.getString`, with the cluster and the handlebar read from the live capabilities.
 *
 * The capabilities are read at the moment of speaking rather than captured once: the motorcycle is
 * identified well after the graph is built, so a snapshot would keep saying every phrase the way
 * the not-yet-known vehicle would say it.
 */
class ResourceSpeechTextResolver(
    context: Context,
    private val capabilities: StateFlow<VehicleCapabilities>
) : SpeechTextResolver {

    private val appContext = context.applicationContext

    override fun resolve(request: SpeechRequest): String {
        val wording = request.token.phrases().forCluster(capabilities.value.segmentDisplay)
        if (wording == Resources.ID_NULL) return ""
        return appContext.getString(wording, *request.args.map { it.say() }.toTypedArray())
    }

    override fun help(request: SpeechRequest): String? {
        val names = HandlebarNames.of(capabilities.value.fourWayPad).inOrder.map(appContext::getString)
        return request.helpString()?.let { appContext.getString(it, *names.toTypedArray()) }
    }

    /** A plural passes the count twice: once to pick the form and once to fill its `%d`. */
    private fun SpeechArg.say(): String = when (this) {
        is SpeechArg.Text -> value
        is SpeechArg.Digits -> formatDigits(value)
        is SpeechArg.Quantity -> appContext.resources.getQuantityString(token.plural(), count, count)
        is SpeechArg.Word -> appContext.getString(token.string())
    }

    companion object {
        fun formatDigits(value: String): String {
            val trimmed = value.trim()
            val hasPlus = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            return when {
                digits.isEmpty() -> ""
                hasPlus -> "+ " + digits.asIterable().joinToString(" ")
                else -> digits.asIterable().joinToString(" ")
            }
        }
    }
}
