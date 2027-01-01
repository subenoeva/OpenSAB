package com.opensab.domain.nav.route

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import java.util.Locale
import kotlin.math.roundToInt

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
 * Guidance as the navigation page paints it: the distance above, the bearing below. No maneuver is
 * ever set, because the route knows none. The same guidance always writes an equal instruction, so
 * the cluster is redrawn only when what it shows changes.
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

    fun searching(): NavInstruction = instruction(title = text.resolve(RouteWord.SEARCHING_GPS))

    fun write(guidance: RouteGuidance): NavInstruction {
        if (guidance.status == RouteStatus.ARRIVED) {
            return instruction(title = text.resolve(RouteWord.ARRIVED), maneuver = ManeuverType.DESTINATION)
        }
        val bearing = text.resolve(compass(guidance.bearingDegrees))
        val detail = when (guidance.status) {
            RouteStatus.OFF_ROUTE -> listOf(text.resolve(RouteWord.OFF_ROUTE), bearing)
            RouteStatus.WRONG_WAY -> listOf(text.resolve(RouteWord.WRONG_WAY), bearing)
            RouteStatus.APPROACHING -> listOf(bearing, text.resolve(RouteWord.ROUTE_START))
            else -> listOfNotNull(
                bearing,
                guidance.pointName ?: text.resolve(RouteWord.ROUTE_END).takeIf { guidance.toEnd },
            )
        }.joinToString(" - ")
        val distance = distance(guidance.distanceMeters)
        return instruction(title = distance, distance = distance, detail = detail)
    }

    private fun instruction(
        title: String,
        distance: String = "",
        detail: String = "",
        maneuver: ManeuverType = ManeuverType.UNKNOWN,
    ) = NavInstruction(
        title = title,
        streetName = detail,
        distanceFormatted = distance,
        maneuver = maneuver,
        timestamp = 0L,
        fromOwnRoute = true,
    )

    private fun compass(degrees: Double): RouteWord = RouteWord.entries[(degrees / 45.0).roundToInt().mod(8)]

    private fun distance(meters: Double): String {
        val step = if (meters < 300) 10 else 50
        val rounded = (meters / step).roundToInt() * step
        return when {
            rounded < 1_000 -> "$rounded m"
            meters < 9_950 -> String.format(text.locale, "%.1f km", meters / 1_000)
            else -> String.format(text.locale, "%.0f km", meters / 1_000)
        }
    }
}
