package com.opensab.domain.nav.route

import com.opensab.domain.nav.NavInstruction
import java.util.Locale

/** The words the route guidance puts on the cluster. Bearings start at north and go clockwise. */
enum class RouteWord {
    NORTH, NORTHEAST, EAST, SOUTHEAST, SOUTH, SOUTHWEST, WEST, NORTHWEST,
    ROUTE_START, ROUTE_END, OFF_ROUTE, WRONG_WAY, SEARCHING_GPS, ARRIVED,
}

interface RouteTextResolver {
    val locale: Locale
    fun resolve(word: RouteWord): String
}

/**
 * Puts the words of one language on the own route: the distance above, the bearing below. What it
 * writes is for that moment and is never kept, or it would stay in a language that may change.
 */
class RouteInstructionWriter(private val text: RouteTextResolver) {

    /** [instruction] with its words, if it came without them. Any other comes back as it is. */
    fun write(instruction: NavInstruction): NavInstruction {
        val cue = instruction.route ?: return instruction
        val headline = headline(cue.headline)
        return instruction.copy(
            title = headline,
            distanceFormatted = if (cue.headline is RouteHeadline.Distance) headline else "",
            streetName = detail(cue.detail),
        )
    }

    fun headline(headline: RouteHeadline): String = when (headline) {
        is RouteHeadline.Word -> text.resolve(headline.word)
        is RouteHeadline.Distance -> with(headline.distance) {
            when (unit) {
                RouteUnit.METERS -> "$amount m"
                RouteUnit.KILOMETERS -> String.format(text.locale, "%.${amount.scale()}f km", amount)
            }
        }
    }

    fun detail(parts: List<RoutePart>): String = parts.joinToString(" - ") {
        when (it) {
            is RoutePart.Word -> text.resolve(it.word)
            is RoutePart.Name -> it.name
        }
    }
}
