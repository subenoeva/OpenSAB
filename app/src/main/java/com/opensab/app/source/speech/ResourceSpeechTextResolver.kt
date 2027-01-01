package com.opensab.app.source.speech

import android.content.Context
import android.content.res.Resources
import com.opensab.app.source.nav.ResourceRouteTextResolver
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.sab.session.vehicle.VehicleCapabilities
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * [SpeechTextResolver] over `Context.getString`, in the language chosen for the voice and worded for
 * the cluster and the handlebar of the live capabilities.
 *
 * The capabilities are read at the moment of speaking rather than captured once: the motorcycle is
 * identified well after the graph is built, so a snapshot would keep saying every phrase the way
 * the not-yet-known vehicle would say it.
 */
class ResourceSpeechTextResolver(
    private val language: StateFlow<SpokenLanguage>,
    private val capabilities: StateFlow<VehicleCapabilities>
) : SpeechTextResolver {

    override val locale: Locale get() = language.value.locale

    override fun now(): SpeechTextResolver = ResourceSpeechTextResolver(MutableStateFlow(language.value), capabilities)

    override fun resolve(request: SpeechRequest): String {
        val wording = request.token.phrases().forCluster(capabilities.value.segmentDisplay)
        if (wording == Resources.ID_NULL) return ""
        val context = language.value.context
        return context.getString(wording, *request.args.map { it.say(context) }.toTypedArray())
    }

    override fun help(request: SpeechRequest): String? {
        val context = language.value.context
        val names = HandlebarNames.of(capabilities.value.fourWayPad).inOrder.map(context::getString)
        return request.helpString()?.let { context.getString(it, *names.toTypedArray()) }
    }

    /** A plural passes the count twice: once to pick the form and once to fill its `%d`. */
    private fun SpeechArg.say(context: Context): String = when (this) {
        is SpeechArg.Text -> value
        is SpeechArg.Digits -> formatDigits(value)
        is SpeechArg.Quantity -> context.resources.getQuantityString(token.plural(), count, count)
        is SpeechArg.Word -> context.getString(token.string())
        is SpeechArg.RouteHeadline -> context.routeWriter().headline(value)
        is SpeechArg.RouteDetail -> context.routeWriter().detail(parts)
    }

    /** Over the context of this phrase, and not the one of the cluster. */
    private fun Context.routeWriter() = RouteInstructionWriter(ResourceRouteTextResolver { this })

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
